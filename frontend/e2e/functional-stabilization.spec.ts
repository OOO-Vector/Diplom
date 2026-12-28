import { randomUUID } from "node:crypto";
import { expect, test, type Page } from "@playwright/test";

test.skip(!process.env.E2E_BACKEND_URL, "Requires a server-backed application");

async function signUp(page: Page, name: string) {
  const email = `stabilization-${randomUUID()}@example.test`;
  const password = "stabilization fixture password";
  await page.goto("/register");
  await page.getByLabel("Display name").fill(name);
  await page.getByLabel("Email", { exact: true }).fill(email);
  await page.getByLabel("Password", { exact: true }).fill(password);
  await page.getByRole("button", { name: "Register", exact: true }).click();
  await expect(page.getByRole("heading", { name: "Sign in" })).toBeVisible();
  await page.getByLabel("Email", { exact: true }).fill(email);
  await page.getByLabel("Password", { exact: true }).fill(password);
  const response = page.waitForResponse(
    (request) => new URL(request.url()).pathname === "/api/v1/auth/login",
  );
  await page.getByRole("button", { name: "Sign in", exact: true }).click();
  const login = await response;
  expect(login.status()).toBe(200);
  const { accessToken } = await login.json();
  await expect(page.getByRole("heading", { name: "Projects" })).toBeVisible();
  return { email, headers: { Authorization: `Bearer ${accessToken}` } };
}

async function createProject(page: Page, name: string) {
  await page.getByLabel("Project name").fill(name);
  await page
    .getByRole("button", { name: "Create project", exact: true })
    .click();
  await expect(
    page.getByRole("heading", { name: "Project tasks" }),
  ).toBeVisible();
  return new URL(page.url()).pathname.replace(/\/tasks$/, "");
}

test("guards new and revised ADRs until discard or successful save", async ({
  page,
}, testInfo) => {
  await page.setViewportSize({ width: 1920, height: 1080 });
  const { headers } = await signUp(page, "Stabilization ADR owner");
  const project = await createProject(page, "Stabilization ADR workspace");
  const source = await page.request.post(
    `/api/v1${project}/knowledge-sources`,
    {
      headers: { ...headers, "Idempotency-Key": randomUUID() },
      data: {
        title: "Reservation policy",
        text: "Room bookings cannot overlap.",
      },
    },
  );
  expect(source.status()).toBe(201);
  await page.getByRole("link", { name: "Decisions", exact: true }).click();
  const newProposal = page.getByRole("link", { name: "New proposal" });
  await newProposal.click();
  const title = page.getByLabel("Title", { exact: true });
  const projectSource = page.getByRole("combobox", { name: "Project source" });
  const cancel = page.getByRole("link", { name: "Cancel", exact: true });
  const discard = page.getByRole("dialog", {
    name: "Discard unsaved proposal changes?",
  });

  await title.fill("Changed then reverted");
  await title.clear();
  await cancel.click();
  await expect(newProposal).toBeVisible();
  await newProposal.click();
  await title.fill("Keep the reservation check");
  await page
    .getByLabel("Context", { exact: true })
    .fill("The same room can be booked twice.");
  await cancel.click();
  await expect(discard).toBeVisible();
  await expect(
    discard.getByRole("button", { name: "Keep editing" }),
  ).toBeFocused();
  await page.screenshot({
    path: testInfo.outputPath("adr-discard-dialog.png"),
  });
  await page.keyboard.press("Escape");
  await expect(discard).toBeHidden();
  await expect(title).toHaveValue("Keep the reservation check");

  await page.evaluate(() => history.back());
  await expect(discard).toBeVisible();
  await discard.getByRole("button", { name: "Keep editing" }).click();
  await expect(discard).toBeHidden();
  const unload = page.waitForEvent("dialog").then(async (dialog) => {
    expect(dialog.type()).toBe("beforeunload");
    await dialog.dismiss();
  });
  await page.evaluate(() => {
    setTimeout(() => location.reload(), 0);
  });
  await unload;
  await expect(title).toHaveValue("Keep the reservation check");

  await page
    .getByLabel("Decision", { exact: true })
    .fill("Validate booking overlap.");
  await page
    .getByLabel("Rationale", { exact: true })
    .fill("Conflicting bookings cannot be fulfilled.");
  await projectSource.selectOption({ label: "Reservation policy" });
  let rejected = false;
  // Fail one submission at the HTTP boundary, then exercise real persistence.
  await page.route(`**/api/v1${project}/decisions`, async (route) => {
    if (rejected || route.request().method() !== "POST")
      return route.fallback();
    rejected = true;
    await route.fulfill({
      status: 503,
      json: { status: 503, title: "Unavailable" },
    });
  });
  const save = page.getByRole("button", { name: "Save proposal" });
  await save.click();
  await expect(page.getByRole("alert")).toContainText(
    "temporarily unavailable",
  );
  await expect(title).toHaveValue("Keep the reservation check");
  await expect(projectSource).not.toHaveValue("");
  const posting = page.waitForResponse(
    (response) =>
      response.url().endsWith(`/api/v1${project}/decisions`) &&
      response.request().method() === "POST",
  );
  await save.click();
  const created = await posting;
  expect(created.status()).toBe(201);
  const { decisionId } = await created.json();
  await expect(
    page.getByRole("heading", { name: "Decisions and ML conflict detection" }),
  ).toBeVisible();

  await page.goto(`${project}/decisions/${decisionId}/revise`);
  await expect(
    page.getByRole("heading", { name: "New decision version" }),
  ).toBeVisible();
  await title.fill("Unsaved revision");
  await page.getByRole("button", { name: "Expand projects sidebar" }).click();
  await page
    .getByRole("complementary", { name: "Projects" })
    .getByRole("link", { name: "Stabilization ADR workspace" })
    .click();
  await expect(discard).toBeVisible();
  await discard.getByRole("button", { name: "Keep editing" }).click();
  await expect(title).toHaveValue("Unsaved revision");
  await cancel.click();
  await discard.getByRole("button", { name: "Discard changes" }).click();
  await expect(newProposal).toBeVisible();
  await page.goto(`${project}/decisions/${decisionId}/revise`);
  await expect(title).toHaveValue("");
  await title.fill("Saved revision");
  await page
    .getByLabel("Context", { exact: true })
    .fill("The same room can be booked twice.");
  await page
    .getByLabel("Decision", { exact: true })
    .fill("Reject overlapping bookings.");
  await page
    .getByLabel("Rationale", { exact: true })
    .fill("Conflicting bookings cannot be fulfilled.");
  await projectSource.selectOption({ label: "Reservation policy" });
  await save.click();
  await expect(
    page.getByRole("heading", { name: "Decisions and ML conflict detection" }),
  ).toBeVisible();
  const versions = await page.request.get(
    `/api/v1${project}/decisions/${decisionId}/versions`,
    { headers },
  );
  expect((await versions.json()).items).toHaveLength(2);
});

test("refreshes both project lists after a separate Owner session removes a Member", async ({
  page,
  browser,
  baseURL,
}, testInfo) => {
  const owner = await signUp(page, "Stabilization membership owner");
  const name = "Stabilization membership workspace";
  const project = await createProject(page, name);
  const memberContext = await browser.newContext({
    baseURL,
    ignoreHTTPSErrors: baseURL === "https://localhost:18443",
  });
  try {
    const teammate = await memberContext.newPage();
    const member = await signUp(teammate, "Stabilization teammate");
    const added = await page.request.post(`/api/v1${project}/members`, {
      headers: owner.headers,
      data: { email: member.email },
    });
    expect(added.status()).toBe(201);
    await teammate.getByRole("link", { name: "Profile", exact: true }).click();
    await teammate
      .getByRole("link", { name: "Projects", exact: true })
      .first()
      .click();
    const available = teammate.getByRole("list", {
      name: "Available projects",
    });
    const sidebar = teammate.getByRole("complementary", { name: "Projects" });
    await expect(available.getByText(name)).toBeVisible();
    await expect(sidebar.getByText(name)).toHaveCount(1);

    await page.goto(`${project}/settings/user`);
    await page.getByRole("button", { name: "Remove", exact: true }).click();
    await page.getByRole("button", { name: "Confirm", exact: true }).click();
    await expect(page.getByText("Stabilization teammate")).toHaveCount(0);
    const denied = await teammate.request.get(`/api/v1${project}`, {
      headers: member.headers,
    });
    expect(denied.status()).toBe(404);
    await teammate.getByRole("link", { name: "Profile", exact: true }).click();
    await teammate
      .getByRole("link", { name: "Projects", exact: true })
      .first()
      .click();
    await expect(
      teammate.getByText("No projects yet. Create a project to get started."),
    ).toBeVisible();
    await expect(sidebar.getByText(name)).toHaveCount(0);
    await teammate.screenshot({
      path: testInfo.outputPath("revoked-member-projects.png"),
    });
  } finally {
    await memberContext.close();
  }
});
