import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { createMemoryRouter, Outlet, RouterProvider } from "react-router-dom";
import { afterEach, expect, it, vi } from "vitest";
import { authSession } from "../src/features/account/authSession";
import ProjectMemoryPage from "../src/pages/ProjectMemoryPage";
import { ServerGitHub } from "../src/pages/ServerGitHub";

const projectId = "00000000-0000-4000-8000-000000000001";
const sourceId = "00000000-0000-4000-8000-000000000002";
const versionId = "00000000-0000-4000-8000-000000000003";
const project = "/projects/" + projectId;

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

function open(path: string, element: React.ReactNode, owner: boolean) {
  const router = createMemoryRouter(
    [
      {
        element: (
          <Outlet context={{ archived: false, isProjectOwner: owner }} />
        ),
        children: [{ path: "/projects/:projectId/" + path, element }],
      },
    ],
    {
      initialEntries: [project + "/" + path],
      future: { v7_relativeSplatPath: true },
    },
  );
  render(
    <QueryClientProvider
      client={
        new QueryClient({ defaultOptions: { queries: { retry: false } } })
      }
    >
      <RouterProvider router={router} future={{ v7_startTransition: true }} />
    </QueryClientProvider>,
  );
}

it("adds manual memory through the API and reads the returned version", async () => {
  const version = {
    id: versionId,
    version: 1,
    title: "Runtime conventions",
    indexStatus: "pending",
  };
  const source = { id: sourceId, latestVersion: version };
  let created = false;
  vi.spyOn(authSession, "request").mockImplementation(
    async (schema, config) => {
      if (config.method === "POST") {
        expect(config.url).toBe(project + "/knowledge-sources");
        expect(config.headers?.["Idempotency-Key"]).toBeTruthy();
        expect(config.data).toEqual({
          title: "Runtime conventions",
          text: "Сервис использует PostgreSQL.",
        });
        created = true;
        return schema.parse(source);
      }
      if (config.url.endsWith("/knowledge-sources"))
        return schema.parse({
          items: created ? [source] : [],
          totalPages: Number(created),
        });
      if (config.url.endsWith("/versions"))
        return schema.parse({ items: [version], totalPages: 1 });
      expect(config.url).toBe(
        project + "/knowledge-sources/" + sourceId + "/versions/" + versionId,
      );
      return schema.parse({ version, text: "Сервис использует PostgreSQL." });
    },
  );
  open("memory", <ProjectMemoryPage />, false);
  await screen.findByText("No project sources yet.");
  fireEvent.change(screen.getByLabelText("Title"), {
    target: { value: "Runtime conventions" },
  });
  fireEvent.change(screen.getByLabelText("Text"), {
    target: { value: "Сервис использует PostgreSQL." },
  });
  fireEvent.click(screen.getByRole("button", { name: "Add source" }));
  expect(await screen.findByText("Сервис использует PostgreSQL.")).toBeTruthy();
  expect(screen.getByText("Version 1 · Not indexed")).toBeTruthy();
});

it("permits Member read access to GitHub while hiding connection writes and unsafe links", async () => {
  vi.spyOn(authSession, "request").mockImplementation(
    async (schema, config) => {
      if (config.url.endsWith("/connection"))
        return schema.parse({
          status: "active",
          repositoryOwner: "team",
          repositoryName: "project",
          repositoryId: "123",
          revision: 1,
        });
      if (config.url.endsWith("/backlogs"))
        return schema.parse({ items: [], totalPages: 0 });
      expect(config.url).toBe(project + "/github/issue-mappings");
      const shared = {
        connectionId: sourceId,
        remoteState: "open",
        syncState: "synced",
        issueId: "42",
      };
      return schema.parse({
        items: [
          {
            ...shared,
            taskId: versionId,
            issueNumber: 5,
            issueUrl: "https://github.com/team/project/issues/5",
          },
          {
            ...shared,
            taskId: projectId,
            issueNumber: 6,
            issueUrl: "javascript:alert(1)",
          },
        ],
        totalPages: 1,
      });
    },
  );
  open("settings/github", <ServerGitHub projectId={projectId} />, false);
  expect(await screen.findByText("team/project · active")).toBeTruthy();
  expect(
    (await screen.findByRole("link", { name: "Issue #5" })).getAttribute(
      "href",
    ),
  ).toBe("https://github.com/team/project/issues/5");
  expect(screen.queryByRole("link", { name: "Issue #6" })).toBeNull();
  expect(screen.queryByRole("button", { name: "Disconnect" })).toBeNull();
  expect(screen.queryByLabelText("Installation ID")).toBeNull();
});
