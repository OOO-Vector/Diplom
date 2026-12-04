import { readFile } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import { expect, test, type Page } from "@playwright/test";

const dist = new URL("../dist/", import.meta.url);
const email = "reviewer@example.test";
const password = "test-fixture-password";
const productionOrigin = "https://team-ai-auth.test";
const insecureOrigin = "http://team-ai-auth.test";
const contentTypes: Record<string, string> = {
  js: "text/javascript",
  css: "text/css",
};
const user = {
  id: "e470ed9e-7db3-4d71-b4ca-86168983613b",
  email,
  displayName: "Reviewer",
  isActive: true,
  createdAt: "2026-01-01T00:00:00Z",
  updatedAt: "2026-01-01T00:00:00Z",
};

async function serveBuild(page: Page, origin: string) {
  const caddy = await readFile(
    new URL("../../deployment/Caddyfile", import.meta.url),
    "utf8",
  );
  const policy = caddy.match(/Content-Security-Policy "([^"]+)"/)?.[1];
  if (!policy) throw new Error("Missing production Content Security Policy");
  await page.route(`${origin}/**`, async (route) => {
    const path = new URL(route.request().url()).pathname;
    if (path === "/api/v1/auth/csrf") {
      return route.fulfill({
        json: { headerName: "X-CSRF-Token", token: "fixture-token" },
      });
    }
    if (path === "/api/v1/auth/refresh") return route.fulfill({ status: 401 });
    if (path.startsWith("/api/")) return route.fulfill({ status: 404 });
    if (/^\/assets\/[\w.-]+$/.test(path)) {
      return route.fulfill({
        path: fileURLToPath(new URL(path.slice(1), dist)),
        contentType: contentTypes[path.split(".").at(-1) ?? ""],
      });
    }
    return route.fulfill({
      body: await readFile(new URL("index.html", dist)),
      contentType: "text/html",
      headers: { "Content-Security-Policy": policy },
    });
  });
}

for (const mode of ["login", "register"] as const) {
  test(`${mode} identifies the project and submits only to its HTTPS API`, async ({
    page,
  }) => {
    await serveBuild(page, productionOrigin);
    const path = `/api/v1/auth/${mode}`;
    await page.route(productionOrigin + path, (route) =>
      mode === "login"
        ? route.fulfill({ status: 401 })
        : route.fulfill({
            status: 201,
            json: user,
          }),
    );
    const otherOrigins: string[] = [];
    page.on("request", (request) => {
      if (new URL(request.url()).origin !== productionOrigin)
        otherOrigins.push(request.url());
    });
    await page.goto(`${productionOrigin}/${mode}`);
    await expect(
      page.getByText(/independent university project/),
    ).toBeVisible();
    const form = page.locator("form");
    await expect(form).toHaveAttribute("method", "post");
    await expect(form).toHaveAttribute("action", path);
    await expect(page.getByLabel("Email")).toHaveAttribute(
      "autocomplete",
      "username",
    );
    const input = page.getByLabel("Password", { exact: true });
    await expect(input).toHaveAttribute("type", "password");
    await expect(input).toHaveAttribute(
      "autocomplete",
      mode === "login" ? "current-password" : "new-password",
    );
    if (mode === "register")
      await page.getByLabel("Display name").fill("Reviewer");
    await page.getByLabel("Email").fill(email);
    await input.fill(password);
    const submitted = page.waitForRequest(productionOrigin + path);
    await page
      .getByRole("button", { name: mode === "login" ? "Sign in" : "Register" })
      .click();
    const request = await submitted;
    expect(request.method()).toBe("POST");
    expect(request.headers()["x-csrf-token"]).toBe("fixture-token");
    expect(request.headers()["content-type"]).toContain("application/json");
    expect(request.postDataJSON()).toEqual(
      mode === "login"
        ? { email, password }
        : { email, password, displayName: "Reviewer" },
    );
    if (mode === "register")
      await expect(page).toHaveURL(productionOrigin + "/login");
    else
      await expect(page.getByRole("alert")).toHaveText(
        "The email or password was not accepted.",
      );
    expect(otherOrigins).toEqual([]);
  });
}

test("refuses to follow an authentication redirect", async ({ page }) => {
  await serveBuild(page, productionOrigin);
  const misplaced = `${productionOrigin}/unexpected-auth-target`;
  let destinationRequests = 0;
  await page.route(misplaced, (route) => {
    destinationRequests++;
    return route.fulfill({ status: 204 });
  });
  await page.route(productionOrigin + "/api/v1/auth/login", (route) =>
    route.fulfill({ status: 307, headers: { Location: misplaced } }),
  );
  await page.goto(productionOrigin + "/login");
  await page.getByLabel("Email").fill(email);
  await page.getByLabel("Password", { exact: true }).fill(password);
  await page.getByRole("button", { name: "Sign in" }).click();
  await expect(page.getByRole("alert")).toHaveText(
    "Could not reach the server. Check your connection.",
  );
  expect(destinationRequests).toBe(0);
});

test("refuses to send credentials or acquire CSRF over HTTP", async ({
  page,
}) => {
  await serveBuild(page, insecureOrigin);
  const requests: string[] = [];
  page.on("request", (request) => {
    if (new URL(request.url()).pathname.startsWith("/api/v1/auth/"))
      requests.push(request.url());
  });
  await page.goto(insecureOrigin + "/login");
  await page.getByLabel("Email").fill(email);
  await page.getByLabel("Password", { exact: true }).fill(password);
  await page.getByRole("button", { name: "Sign in" }).click();
  await expect(page.getByRole("alert")).toHaveText(
    "Use HTTPS to sign in or create an account.",
  );
  expect(requests).toEqual([]);
});

test("CSP permits the authenticated GitHub callback exchange", async ({
  page,
}) => {
  await serveBuild(page, productionOrigin);
  const projectId = "986bdc10-88ce-491d-b273-4cb9b948f1ad";
  await page.addInitScript((id) => {
    sessionStorage.setItem(
      "team-ai.github.authorization",
      JSON.stringify({
        projectId: id,
        key: id,
        expiresAt: new Date(Date.now() + 60_000).toISOString(),
      }),
    );
  }, projectId);
  await page.route(productionOrigin + "/api/v1/auth/refresh", (route) =>
    route.fulfill({
      json: {
        user,
        accessToken: "fixture-access",
        tokenType: "Bearer",
        expiresIn: 900,
      },
    }),
  );
  const connection = `${productionOrigin}/api/v1/projects/${projectId}/github/connection`;
  await page.route(connection, (route) =>
    route.fulfill({
      status: 201,
      json: {
        status: "active",
        repositoryOwner: "fixture",
        repositoryName: "repo",
        repositoryId: "42",
        revision: 1,
      },
    }),
  );
  const state = "a".repeat(43);
  await page.goto(
    `${productionOrigin}/github/callback?code=fixture&state=${state}`,
  );
  const submitted = page.waitForRequest(connection);
  await page
    .getByRole("button", { name: "Confirm repository connection" })
    .click();
  const request = await submitted;
  expect(request.headers().authorization).toBe("Bearer fixture-access");
  expect(request.postDataJSON()).toEqual({ code: "fixture", state });
  await expect(page.getByText("Repository connected.")).toBeVisible();
  await expect(page).toHaveURL(productionOrigin + "/github/callback");
});
