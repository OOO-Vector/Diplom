import { randomUUID } from "node:crypto";
import { expect, test } from "@playwright/test";

test("grounds a Cyrillic answer and updates a second browser tab over SSE", async ({
  page,
  context,
}, testInfo) => {
  test.skip(
    !process.env.E2E_BACKEND_URL || process.env.E2E_LIVE_AI !== "1",
    "Requires an authorized live stack and configured answer and embedding providers.",
  );
  test.setTimeout(180_000);
  const email = `frontend-live-${randomUUID()}@example.test`;
  const password = randomUUID();
  await page.goto("/register");
  await page.getByLabel("Display name").fill("Frontend live verification");
  await page.getByLabel("Email").fill(email);
  await page.getByLabel("Password", { exact: true }).fill(password);
  await page.getByRole("button", { name: "Register" }).click();
  await expect(page.getByRole("heading", { name: "Sign in" })).toBeVisible();
  await page.getByLabel("Email").fill(email);
  await page.getByLabel("Password", { exact: true }).fill(password);
  await page.getByRole("button", { name: "Sign in" }).click();
  await page.getByRole("button", { name: "New project" }).click();
  await page
    .getByRole("textbox", { name: "Project name" })
    .fill("Live assistant verification");
  await page.getByRole("button", { name: "Create project" }).click();
  await page.waitForURL(/\/projects\/[^/]+\/tasks$/);
  const project = new URL(page.url()).pathname.replace(/\/tasks$/, "");

  await page.goto(project + "/memory");
  await page.getByLabel("Title").fill("Deployment handover");
  await page
    .getByLabel("Text")
    .fill("Кодовое название окружения для приёмки проекта — Borealis-27.");
  await page.getByRole("button", { name: "Add source" }).click();
  await expect(
    page.getByText("Version 1 · Indexed", { exact: true }),
  ).toBeVisible({ timeout: 90_000 });

  const analytics = await context.newPage();
  await analytics.goto(project + "/analytics");
  await expect(analytics.getByText(/Live updates connected/)).toBeVisible();
  const counter = analytics.getByRole("heading", { name: /^AI operations \(/ });
  const initial = await counter.innerText();

  await page.goto(project + "/chat");
  await page.getByRole("button", { name: "New chat" }).click();
  await page.getByRole("textbox", { name: "Chat name" }).fill("Приёмка");
  await page.getByRole("button", { name: "Create chat" }).click();
  await page
    .getByRole("textbox", { name: "Message" })
    .fill("Как называется окружение для приёмки проекта?");
  await page.getByRole("button", { name: "Send message" }).click();
  const response = page.getByLabel("Assistant response");
  await expect(response).toContainText("Borealis-27", { timeout: 90_000 });
  await response.getByText("Deployment handover", { exact: true }).click();
  await expect(response.getByText("Source version 1")).toBeVisible();
  await expect(counter).not.toHaveText(initial, { timeout: 15_000 });
  await page.screenshot({
    path: testInfo.outputPath("assistant-citation.png"),
    fullPage: true,
  });
  await analytics.screenshot({
    path: testInfo.outputPath("analytics-updated.png"),
    fullPage: true,
  });

  await page.reload();
  await expect(page.getByLabel("Assistant response")).toContainText(
    "Borealis-27",
  );
});
