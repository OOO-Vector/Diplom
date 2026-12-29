import { expect, test, type Page } from "@playwright/test";

const id = (number: number) =>
  `10000000-0000-4000-8000-${String(number).padStart(12, "0")}`;
const projectId = id(1);
const otherProjectId = id(2);
const projects = [
  {
    id: projectId,
    name: "Release workspace",
    description: "Acceptance fixtures for the release workflow.",
    myRole: "owner",
    status: "active",
  },
  {
    id: otherProjectId,
    name: "Separate workspace",
    myRole: "owner",
    status: "active",
  },
] as const;
const project = `/projects/${projectId}`;
const at = "2026-12-03T12:00:00Z";
const specification = {
  id: id(3),
  title: "Release requirements",
  originalFilename: "release-requirements.txt",
  version: 2,
};
const summary = {
  id: id(4),
  specificationId: specification.id,
  version: 3,
  revision: 7,
  status: "draft",
  publicationState: "none",
};
const tasks = [
  {
    id: id(5),
    title: "Production acceptance",
    type: "epic",
    parentTaskId: null,
  },
  {
    id: id(6),
    title: "Validate release readiness",
    type: "story",
    parentTaskId: id(5),
  },
  {
    id: id(7),
    title: "Prepare disposable database",
    type: "task",
    parentTaskId: id(6),
  },
  {
    id: id(8),
    title: "Verify database restore",
    type: "task",
    parentTaskId: id(6),
  },
].map((task, sortOrder) => ({
  ...task,
  sortOrder,
  priority: 2,
  status: "ready",
  description: "Confirm the deployment can recover data from a logical backup.",
  acceptanceCriteria:
    "Verify the migration history and pgvector after restore.",
}));
const graph = {
  ...summary,
  tasks,
  dependencies: [{ blockingTaskId: id(7), blockedTaskId: id(8) }],
};
const version = {
  id: id(10),
  title: "Release requirements",
  version: 2,
  indexStatus: "indexed",
};
const sources = [
  { id: id(9), sourceType: "specification", latestVersion: version },
  {
    id: id(11),
    sourceType: "task",
    latestVersion: {
      ...version,
      id: id(12),
      title: "Recovery checklist",
      indexStatus: "processing",
    },
  },
  {
    id: id(13),
    sourceType: "manual",
    latestVersion: {
      ...version,
      id: id(14),
      title: "Release notes",
      indexStatus: "failed",
    },
  },
];
const citation = {
  sourceId: id(9),
  sourceVersionId: id(10),
  chunkId: id(15),
  title: "Release requirements",
  excerpt: "Restore a logical backup before promotion.",
};
const decision = {
  id: id(17),
  latestVersionId: id(18),
  title: "Retain PostgreSQL",
  decisionKey: "ADR-017",
  revision: 2,
};
const decisionVersion = {
  id: id(18),
  version: 2,
  status: "proposed",
  title: decision.title,
  context: "The service requires transactional storage.",
  decision: "Keep PostgreSQL 16 and pgvector.",
  rationale: "Logical restore and the vector index must remain available.",
};
const measure = (value: number | null) => ({
  value,
  measuredCount: value === null ? 0 : 7,
  missingCount: value === null ? 7 : 0,
});
const metrics = {
  completed: 6,
  failed: 1,
  meanDurationMs: measure(1800),
  medianDurationMs: measure(1100),
  inputTokens: measure(4810),
  outputTokens: measure(null),
};
const outcome = (count: number) => ({ count, ratio: count / 4 });

async function fixture(page: Page, initialAccount = "owner") {
  let account = initialAccount;
  let analyticsDay = "";
  await page.route("**/api/v1/**", async (route) => {
    const url = new URL(route.request().url());
    const path = url.pathname.substring("/api/v1".length);
    if (path === "/auth/login")
      account =
        String(route.request().postDataJSON().email).split("@")[0] ?? "";
    const user = {
      id: id(account === "owner" ? 20 : 21),
      email: `${account}@example.test`,
      displayName: `${account === "owner" ? "Release" : "Another"} Owner`,
      isActive: true,
      createdAt: at,
      updatedAt: at,
    };
    const json = (value: unknown) => route.fulfill({ json: value });
    const list = (items: readonly unknown[]) =>
      json({ items, totalPages: items.length ? 1 : 0 });
    if (path === "/auth/csrf")
      return json({ headerName: "X-CSRF-Token", token: "fixture" });
    if (path === "/auth/logout") {
      account = "";
      return route.fulfill({ status: 204 });
    }
    if (path === "/auth/refresh" || path === "/auth/login") {
      if (!account)
        return route.fulfill({
          status: 401,
          json: { title: "Unauthorized", status: 401 },
        });
      return json({
        user: { ...user, id: id(account === "owner" ? 20 : 21) },
        accessToken: "fixture",
        tokenType: "Bearer",
        expiresIn: 900,
      });
    }
    if (path === "/users/me") return json(user);
    if (path === "/projects") return list(projects);
    const current = projects.find((entry) =>
      path.startsWith(`/projects/${entry.id}`),
    );
    const endpoint =
      current && path.substring(`/projects/${current.id}`.length);
    if (current && !endpoint) return json(current);
    if (endpoint === "/specifications") return list([specification]);
    if (endpoint === `/specifications/${specification.id}`)
      return json(specification);
    if (endpoint === `/specifications/${specification.id}/text`)
      return route.fulfill({
        contentType: "text/plain",
        body: "Verify release images. Restore a logical backup before promotion.",
      });
    if (endpoint === "/backlogs") return list([summary]);
    if (endpoint === `/backlogs/${summary.id}`) return json(graph);
    if (endpoint === "/members")
      return list([
        {
          userId: id(20),
          displayName: "Release Owner",
          role: "owner",
          joinedAt: at,
        },
      ]);
    if (endpoint === "/knowledge-sources") return list(sources);
    const source = sources.find((entry) =>
      endpoint?.startsWith(`/knowledge-sources/${entry.id}/versions`),
    );
    if (source && endpoint?.endsWith("/versions"))
      return list([source.latestVersion]);
    if (source)
      return json({
        version: source.latestVersion,
        text: citation.excerpt,
        chunk: { text: citation.excerpt },
      });
    if (endpoint === "/chat-sessions")
      return list([{ id: id(16), title: "Deployment handover" }]);
    if (endpoint?.endsWith("/messages"))
      return list([
        {
          id: id(22),
          sequence: 1,
          sender: "user",
          content: "How do we validate a release?",
          citations: [],
        },
        {
          id: id(23),
          sequence: 2,
          sender: "assistant",
          content:
            "**Before promotion**\n\n1. Restore the backup.\n2. Verify the migration history.\n\n```text\n25 changesets verified\n```",
          answerStatus: "grounded",
          replyToMessageId: id(22),
          citations: [citation],
        },
      ]);
    if (endpoint === "/decisions") return list([decision]);
    if (endpoint?.endsWith("/versions")) return list([decisionVersion]);
    if (endpoint?.endsWith("/conflict-checks"))
      return list(
        ["possible_conflict", "no_conflict"].map((result, index) => ({
          id: id(30 + index),
          operationId: id(32 + index),
          checkedAt: at,
          result,
          freshness: "current",
          explanationStatus: "available",
          explanation: index
            ? "The proposal keeps the active storage choice."
            : "Replacing transactional storage contradicts the approved ADR.",
          evidence: [
            {
              versionId: id(10),
              citation,
              predictedClass: index ? "no_conflict" : "conflict",
              score: index ? 0 : 0.937,
              threshold: 0.36858537793159485,
              modelVersion: "EXP-15 fixture",
              featureSchemaVersion: "fixture",
            },
          ],
        })),
      );
    if (endpoint === "/github/connection")
      return json({
        status: "active",
        repositoryOwner: "example",
        repositoryName: "release-workspace",
        repositoryId: "123",
        revision: 1,
      });
    if (endpoint === "/github/issue-mappings")
      return list([
        {
          connectionId: id(40),
          taskId: id(8),
          issueId: "42",
          issueNumber: 42,
          issueUrl: "https://github.com/example/release-workspace/issues/42",
          remoteState: "open",
          syncState: "synced",
        },
      ]);
    if (
      current &&
      (endpoint === "/analytics" || endpoint === "/analytics/events")
    ) {
      const day = url.searchParams.get("from")?.slice(0, 10) ?? "2026-12-03";
      analyticsDay = day;
      const snapshot = {
        asOf: at,
        revision: 1,
        operations: [{ ...metrics, type: "decomposition" }],
        operationTotals: { ...metrics, denominator: 7, successRate: 6 / 7 },
        finalReviews: {
          denominator: 4,
          accepted: outcome(2),
          modified: outcome(1),
          rejected: outcome(1),
          correctionsCount: measure(3),
          meanActiveReviewMs: measure(null),
        },
        daily: [
          {
            day,
            completed: 6,
            failed: 1,
            accepted: 2,
            modified: 1,
            rejected: 1,
          },
        ],
      };
      if (endpoint === "/analytics") return json(snapshot);
      return route.fulfill({
        contentType: "text/event-stream",
        body: `id: ${current.id}:1\nevent: snapshot\ndata: ${JSON.stringify(snapshot)}\n\n`,
      });
    }
    return list([]);
  });
  return () => analyticsDay;
}

test.describe("production visual acceptance (deterministic REST/SSE fixtures)", () => {
  test.skip(
    !process.env.E2E_BACKEND_URL,
    "Requires the production build served through Caddy",
  );

  test("wraps a long project title on mobile and shows keyboard focus through the filters", async ({
    page,
  }) => {
    await fixture(page);
    const longName = "InterdisciplinaryCampusResourceReservationRelease".repeat(
      3,
    );
    await page.route("**/api/v1/projects?*", (route) =>
      route.fulfill({
        json: { items: [{ ...projects[0], name: longName }], totalPages: 1 },
      }),
    );
    await page.setViewportSize({ width: 390, height: 844 });
    await page.goto("/projects");
    const list = page.getByRole("list", { name: "Available projects" });
    await expect(list.getByRole("link", { name: longName })).toBeVisible();
    const filters = page.getByRole("group", { name: "Filter projects" });
    await filters.getByRole("searchbox", { name: "Search projects" }).focus();
    await page.keyboard.press("Tab");
    const status = filters.getByRole("combobox", { name: "Status" });
    await expect(status).toBeFocused();
    expect(
      await status.evaluate((node) => getComputedStyle(node).outlineStyle),
    ).toBe("solid");
    expect(
      await page.evaluate(() => document.documentElement.scrollWidth),
    ).toBe(390);
  });

  test("opens the cited historical source version in Project Memory", async ({
    page,
  }) => {
    await fixture(page);
    const latest = {
      ...version,
      id: id(72),
      version: 3,
      title: "Current release requirements",
    };
    const memory = `**/api/v1${project}/knowledge-sources`;
    await page.route(memory + "?*", (route) =>
      route.fulfill({
        json: {
          items: [{ ...sources[0], latestVersion: latest }],
          totalPages: 1,
        },
      }),
    );
    await page.route(memory + `/${citation.sourceId}/versions?*`, (route) =>
      route.fulfill({ json: { items: [latest, version], totalPages: 1 } }),
    );
    await page.goto(project + "/chat");
    await page.getByText(citation.title, { exact: true }).click();
    await page.getByRole("link", { name: "Open in Project Memory" }).click();
    const reader = page.getByRole("region", { name: "Source versions" });
    await expect(
      reader.getByRole("heading", { name: version.title }),
    ).toBeVisible();
    await expect(
      reader.getByRole("combobox", { name: "Source version" }),
    ).toHaveValue(version.id);
    await expect(reader.getByText(citation.excerpt)).toBeVisible();
  });

  test("reconciles all project pages and ignores a list read overtaken by creation", async ({
    page,
  }) => {
    await fixture(page);
    const newProject = { ...projects[0], id: id(65), name: "New workspace" };
    let created = false;
    let holdRefresh = false;
    let refreshStarted = false;
    let releaseRefresh = () => {};
    const refresh = new Promise<void>((resolve) => {
      releaseRefresh = resolve;
    });
    await page.route("**/api/v1/projects?*", async (route) => {
      const { searchParams } = new URL(route.request().url());
      const pageNumber = Number(searchParams.get("page"));
      if (holdRefresh && !created && pageNumber === 0) {
        refreshStarted = true;
        await refresh;
        await route
          .fulfill({ json: { items: [projects[0]], totalPages: 1 } })
          .catch(() => undefined);
        return;
      }
      await route.fulfill({
        json: {
          items:
            pageNumber === 0
              ? [projects[0]]
              : [created ? newProject : projects[1]],
          totalPages: 2,
        },
      });
    });
    await page.route("**/api/v1/projects", (route) => {
      expect(route.request().method()).toBe("POST");
      created = true;
      return route.fulfill({ status: 201, json: newProject });
    });
    await page.route(`**/api/v1/projects/${newProject.id}`, (route) =>
      route.fulfill({ json: newProject }),
    );
    try {
      await page.goto("/projects");
      const sidebar = page.getByRole("complementary", { name: "Projects" });
      await expect(sidebar.getByText(projects[1].name)).toHaveCount(1);
      holdRefresh = true;
      await page.evaluate(() => dispatchEvent(new Event("focus")));
      await expect.poll(() => refreshStarted).toBe(true);
      await page.getByLabel("Project name").fill(newProject.name);
      await page
        .getByRole("button", { name: "Create project", exact: true })
        .click();
      await expect(
        page.getByRole("heading", { name: "Project tasks" }),
      ).toBeVisible();
      await expect(sidebar.getByText(projects[1].name)).toHaveCount(0);
      releaseRefresh();
      await page
        .getByRole("link", { name: "Projects", exact: true })
        .first()
        .click();
      const list = page.getByRole("list", { name: "Available projects" });
      await expect(list.getByText(newProject.name)).toBeVisible();
      await expect(list.getByText(projects[1].name)).toHaveCount(0);
    } finally {
      releaseRefresh();
    }
  });

  test("shows authoritative decomposition timing, stages and retries", async ({
    page,
  }, testInfo) => {
    await fixture(page);
    const operationId = id(60);
    const retryId = id(61);
    const created = new Date(Date.now() - 90_000);
    const timestamp = (offset: number) =>
      new Date(created.getTime() + offset).toISOString();
    let operation = {
      id: operationId,
      status: "queued",
      stage: "queued",
      createdAt: timestamp(0),
      startedAt: null as string | null,
      finishedAt: null as string | null,
      durationMs: null as number | null,
      error: undefined as
        { code: string; message: string; retryable: boolean } | undefined,
    };
    const reading = `**/api/v1${project}/operations/`;
    await page.route(reading + operationId, (route) =>
      route.fulfill({ json: operation }),
    );
    const retry = {
      ...operation,
      id: retryId,
      createdAt: timestamp(95_000),
    };
    await page.route(reading + retryId, (route) =>
      route.fulfill({ json: retry }),
    );
    await page.route(reading + operationId + "/retries", (route) => {
      expect(route.request().method()).toBe("POST");
      expect(route.request().headers()["idempotency-key"]).toBeTruthy();
      return route.fulfill({ status: 202, json: retry });
    });

    await page.goto(`${project}/tasks?operation=${operationId}`);
    const progress = page.getByRole("region", { name: "Decomposition status" });
    const meter = progress.getByRole("progressbar");
    const timer = progress.getByRole("timer");
    await expect(progress).toContainText("Waiting for a worker");
    await expect(timer).toHaveText(/Elapsed 1 min \d+ s/);
    await expect(meter).toBeVisible();
    expect(await meter.getAttribute("value")).toBeNull();
    operation = {
      ...operation,
      status: "running",
      stage: "execute",
      startedAt: timestamp(2000),
    };
    await expect(progress).toContainText(
      "Generating and validating the backlog",
    );
    await page.setViewportSize({ width: 1366, height: 768 });
    await progress.screenshot({
      path: testInfo.outputPath("decomposition-running.png"),
    });
    await page.getByRole("link", { name: "Decisions", exact: true }).click();
    await expect(
      page.getByRole("heading", {
        name: "Decisions and ML conflict detection",
      }),
    ).toBeVisible();
    await page.reload();
    await page.getByRole("link", { name: "Tasks", exact: true }).click();
    await expect(timer).toHaveText(/Elapsed 1 min \d+ s/);
    operation = { ...operation, stage: "retry_wait" };
    await expect(progress).toContainText("Waiting for a scheduled retry");
    await page.setViewportSize({ width: 390, height: 844 });
    await progress.screenshot({
      path: testInfo.outputPath("decomposition-retry-mobile.png"),
    });

    operation = {
      ...operation,
      status: "failed",
      stage: "failed",
      finishedAt: timestamp(95_000),
      durationMs: 93_000,
      error: {
        code: "PROVIDER_UNAVAILABLE",
        message: "Unavailable",
        retryable: true,
      },
    };
    await expect(progress.getByText("Failed", { exact: true })).toBeVisible();
    await expect(progress.getByText(operationId)).toBeVisible();
    await expect(timer).toHaveText("Elapsed 1 min 35 s");
    await expect(meter).toHaveCount(0);
    await progress.getByRole("button", { name: "Retry decomposition" }).click();
    await expect(page).toHaveURL(new RegExp(`operation=${retryId}`));
    await expect(progress).toContainText("Waiting for a worker");
    Object.assign(retry, {
      status: "completed",
      stage: "complete",
      finishedAt: timestamp(99_000),
    });
    await expect(progress).toContainText("Backlog draft created");
    await expect(timer).toHaveText("Elapsed 4 s");
  });

  test("identifies a cycle, keeps the edits and saves a corrected dependency", async ({
    page,
  }, testInfo) => {
    await fixture(page);
    let persisted = graph;
    await page.route(`**/api/v1${project}/backlogs/${summary.id}`, (route) =>
      route.fulfill({ json: persisted }),
    );
    await page.route(
      `**/api/v1${project}/backlogs/${summary.id}/dependencies`,
      (route) => {
        const { dependencies } = route.request().postDataJSON();
        expect(route.request().headers()["if-match"]).toBe('"7"');
        if (
          dependencies.some(
            (edge: (typeof graph.dependencies)[number]) =>
              edge.blockingTaskId === id(8) && edge.blockedTaskId === id(7),
          )
        ) {
          return route.fulfill({
            status: 422,
            json: {
              status: 422,
              title: "Unprocessable Content",
              code: "DEPENDENCY_CYCLE",
              fieldErrors: [
                { field: "dependencies", message: "Invalid dependency graph" },
              ],
            },
          });
        }
        persisted = { ...graph, revision: 8, dependencies };
        return route.fulfill({ json: persisted });
      },
    );
    await page.setViewportSize({ width: 1920, height: 1080 });
    await page.goto(`${project}/tasks`);
    await page
      .getByRole("button", { name: /Prepare disposable database/ })
      .click();
    await page
      .getByRole("button", { name: "Dependencies", exact: true })
      .click();
    const cycle = page.getByRole("checkbox", {
      name: "Verify database restore",
    });
    const submit = page.getByRole("button", { name: "Save dependencies" });
    const approve = page.getByRole("button", { name: "Approve backlog" });
    await cycle.check();
    await submit.click();
    const alert = page.getByRole("alert");
    await expect(alert).toContainText("Circular dependency detected");
    await expect(alert).toContainText("Verify database restore");
    await expect(cycle).toBeChecked();
    await expect(cycle).toHaveAttribute("aria-invalid", "true");
    await expect(approve).toBeDisabled();
    expect(persisted).toEqual(graph);
    await alert.scrollIntoViewIfNeeded();
    await page.screenshot({
      path: testInfo.outputPath("dependency-cycle.png"),
    });
    await cycle.uncheck();
    await expect(cycle).not.toHaveAttribute("aria-invalid");
    await page
      .getByRole("checkbox", { name: "Validate release readiness" })
      .check();
    await submit.click();
    await expect(page.getByText("Dependencies saved.")).toBeVisible();
    await expect(approve).toBeEnabled();
    await expect(page.getByRole("alert")).toHaveCount(0);
    expect(persisted.dependencies).toContainEqual({
      blockingTaskId: id(6),
      blockedTaskId: id(7),
    });
    await page.reload();
    await expect(
      page.getByRole("list", { name: "Dependencies" }),
    ).toContainText(
      "Validate release readiness blocks Prepare disposable database",
    );
  });

  test("analytics restores UTC dates across navigation, history, reload, projects and accounts", async ({
    page,
  }) => {
    const apiDay = await fixture(page);
    await page.goto(project + "/analytics?start=2026-10-12&end=2026-10-13");
    await expect.poll(apiDay).toBe("2026-10-12");
    await page.getByRole("button", { name: "Custom range" }).click();
    const calendar = page.getByRole("dialog", { name: "Custom date range" });
    await calendar.getByRole("button", { name: "Oct 14, 2026" }).click();
    await calendar.getByRole("button", { name: "Oct 16, 2026" }).click();
    const snapshot = page.waitForRequest(
      (request) =>
        new URL(request.url()).searchParams.get("to") ===
        "2026-10-17T00:00:00.000Z",
    );
    await calendar.getByRole("button", { name: "Apply range" }).click();
    await snapshot;
    await expect.poll(apiDay).toBe("2026-10-14");
    const projectNavigation = page.getByRole("navigation", {
      name: "Project sections",
    });
    await projectNavigation.getByRole("link", { name: "Tasks" }).click();
    await projectNavigation.getByRole("link", { name: "Analytics" }).click();
    await expect(page).toHaveURL(/start=2026-10-14&end=2026-10-16$/);
    await page.reload();
    await expect(page).toHaveURL(/start=2026-10-14&end=2026-10-16$/);
    await page.getByRole("button", { name: "Last 7 days" }).click();
    await expect(
      page.getByRole("button", { name: "Last 7 days", pressed: true }),
    ).toBeVisible();
    await page.goBack();
    await expect(page).toHaveURL(/start=2026-10-14&end=2026-10-16$/);
    await page.goForward();
    await expect(
      page.getByRole("button", { name: "Last 7 days", pressed: true }),
    ).toBeVisible();
    await page
      .getByRole("navigation", { name: "Project list" })
      .getByText("Separate workspace")
      .click();
    await expect(
      page.getByRole("button", { name: "Last 30 days", pressed: true }),
    ).toBeVisible();
    await page
      .getByRole("navigation", { name: "Project list" })
      .getByText("Release workspace")
      .click();
    await expect(
      page.getByRole("button", { name: "Last 7 days", pressed: true }),
    ).toBeVisible();
    await page.getByRole("link", { name: "Profile" }).click();
    await page.getByRole("button", { name: "Sign out" }).click();
    await page.getByLabel("Email").fill("another@example.test");
    await page.getByLabel("Password", { exact: true }).fill("fixture password");
    await page.getByRole("button", { name: "Sign in" }).click();
    await expect(
      page.getByRole("heading", { name: "Account settings" }),
    ).toBeVisible();
    await page.goto(project + "/analytics");
    await expect(
      page.getByRole("button", { name: "Last 30 days", pressed: true }),
    ).toBeVisible();
  });

  for (const [width, height] of [
    [1920, 1080],
    [1366, 768],
    [1280, 800],
    [1024, 768],
    [390, 844],
  ] as const) {
    test(`captures project workflows at ${width}×${height}`, async ({
      page,
    }, info) => {
      test.setTimeout(75_000);
      await page.setViewportSize({ width, height });
      await fixture(page);
      const capture = async (name: string) => {
        await expect(page.locator("h1").first()).toBeVisible();
        await page.evaluate(() => document.fonts.ready);
        expect(
          await page.evaluate(() => document.documentElement.scrollWidth),
        ).toBeLessThanOrEqual(width);
        await page.screenshot({
          path: info.outputPath(`${name}.png`),
          animations: "disabled",
          fullPage: true,
        });
      };
      await page.goto(project + "/tasks");
      await expect(
        page.getByText("Loaded file: release-requirements.txt"),
      ).toBeVisible();
      await page.getByRole("button", { name: "Show extracted text" }).click();
      await expect(
        page.getByText(
          "Verify release images. Restore a logical backup before promotion.",
        ),
      ).toBeVisible();
      await capture("01-specification-and-backlog");
      await page.getByRole("button", { name: "Hide extracted text" }).click();
      await page
        .getByRole("button", { name: "Collapse Production acceptance" })
        .click();
      await expect(
        page.getByRole("button", { name: "Verify database restore" }),
      ).toHaveCount(0);
      await page
        .getByRole("button", { name: "Expand Production acceptance" })
        .click();
      await page
        .getByRole("button", { name: "Verify database restore" })
        .click();
      await capture("02-task-editor");
      if (width === 1366) {
        const editor = page.getByRole("region", { name: "Task editor" });
        await editor
          .getByLabel("Title", { exact: true })
          .fill("Unsaved restore title");
        const anotherTask = page.getByRole("button", {
          name: "Prepare disposable database",
          exact: true,
        });
        await anotherTask.click();
        await expect(
          page.getByRole("dialog", { name: "Discard unsaved task edits?" }),
        ).toBeVisible();
        await page.getByRole("button", { name: "Keep editing" }).click();
        await expect(editor.getByLabel("Title", { exact: true })).toHaveValue(
          "Unsaved restore title",
        );
        await anotherTask.click();
        await page.getByRole("button", { name: "Discard changes" }).click();
        await page
          .getByRole("button", { name: "Verify database restore", exact: true })
          .click();
      }
      await page
        .getByRole("button", { name: "Dependencies", exact: true })
        .click();
      await page.getByLabel("Search dependencies").fill("database");
      await expect(
        page.getByRole("checkbox", { name: "Prepare disposable database" }),
      ).toBeChecked();
      await capture("03-dependency-selection");
      await page.goto(project + "/analytics");
      await expect(
        page.getByRole("heading", { name: "AI operations (7)" }),
      ).toBeVisible();
      await capture("04-analytics");
      await page.getByRole("button", { name: "Custom range" }).click();
      await expect(
        page.getByRole("dialog", { name: "Custom date range" }),
      ).toBeVisible();
      await capture("05-analytics-calendar");
      await page.keyboard.press("Escape");
      await page.goto(project + "/chat");
      await expect(page.getByText("25 changesets verified")).toBeVisible();
      await page.getByText("Release requirements", { exact: true }).click();
      await capture("06-assistant-citation");
      await page.goto(project + "/memory");
      await expect(page.getByLabel("Source type")).toBeVisible();
      await capture("07-memory");
      await page.getByLabel("Source type").selectOption("manual");
      const sourceVersion = page.getByRole("region", {
        name: "Source versions",
      });
      await expect(
        sourceVersion
          .locator(".status-pill")
          .filter({ hasText: /^Version 2$/ }),
      ).toBeVisible();
      await expect(
        sourceVersion.getByText("Indexing failed", { exact: true }),
      ).toBeVisible();
      await capture("08-memory-failed");
      await page.goto(project + "/decisions/new");
      await expect(
        page.getByRole("combobox", { name: /^Project source/ }),
      ).toBeEnabled();
      await capture("09-decision-proposal");
      await page.goto(project + "/decisions");
      await expect(page.getByText(/Possible conflict · current/)).toBeVisible();
      await page
        .getByText(/No conflict found among checked evidence · current/)
        .click();
      await capture("10-conflict-results");
      await page.goto(project + "/settings/github");
      const connection = page.getByRole("region", {
        name: "Repository connection",
      });
      await expect(
        connection.getByText("example/release-workspace"),
      ).toBeVisible();
      await expect(
        connection.getByText("active", { exact: true }),
      ).toBeVisible();
      await capture("11-github");
      for (const [name, path] of [
        ["12-project-settings", project + "/settings"],
        ["13-project-members", project + "/settings/user"],
        ["14-account-settings", "/profile"],
        ["15-projects", "/projects"],
        ["16-inbox", "/inbox"],
      ] as const) {
        await page.goto(path);
        await capture(name);
      }
    });
  }

  test("captures unauthenticated registration and sign-in", async ({
    page,
  }, info) => {
    await fixture(page, "");
    for (const path of ["/register", "/login"]) {
      await page.goto(path);
      await expect(page.getByLabel("Email")).toBeVisible();
      await page.screenshot({
        path: info.outputPath(`${path.slice(1)}.png`),
        animations: "disabled",
      });
    }
  });

  test("captures distinct loading, empty and error states", async ({
    page,
  }, info) => {
    await fixture(page);
    let release!: () => void;
    const loading = new Promise<void>((resolve) => {
      release = resolve;
    });
    await page.route("**/knowledge-sources?**", async (route) => {
      await loading;
      await route.fulfill({ json: { items: [], totalPages: 0 } });
    });
    await page.goto(project + "/memory");
    await expect(page.getByText("Loading sources…")).toBeVisible();
    await page.screenshot({ path: info.outputPath("memory-loading.png") });
    release();
    await expect(page.getByText("No project sources yet.")).toBeVisible();
    await page.screenshot({ path: info.outputPath("memory-empty.png") });
    await page.route("**/analytics?**", (route) =>
      route.fulfill({
        status: 403,
        json: {
          status: 403,
          title: "Access denied",
          detail: "Analytics access is unavailable in this workspace.",
        },
      }),
    );
    await page.goto(project + "/analytics");
    await expect(
      page.getByText("You do not have permission to perform this action."),
    ).toBeVisible();
    await page.screenshot({ path: info.outputPath("analytics-error.png") });
  });
});
