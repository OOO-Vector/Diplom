// @vitest-environment-options {"url": "https://team-ai.test"}
import { AxiosError, AxiosHeaders } from "axios";
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { createMemoryRouter, Outlet, RouterProvider } from "react-router-dom";
import { expect, it, vi } from "vitest";
import { App } from "../src/app/App";
import { router } from "../src/app/router";
import { authSession } from "../src/features/account/authSession";
import { ServerPlanning } from "../src/pages/ServerPlanning";
import { httpClient } from "../src/shared/api/httpClient";

it("uploads a specification and loads the backlog after the server operation settles", async () => {
  const originalAdapter = httpClient.defaults.adapter;
  const project = {
    id: "cd19b126-cb45-4f64-9a5a-a4346d01a148",
    name: "Specification project",
    myRole: "member",
    status: "active",
  };
  const user = {
    id: "64d334c3-0b10-4288-930c-6039620200c8",
    email: "member@example.test",
    displayName: "Test member",
    isActive: true,
    createdAt: "2026-01-01T00:00:00Z",
    updatedAt: "2026-01-01T00:00:00Z",
  };
  const path = `/projects/${project.id}`;
  const collection = `${path}/specifications`;
  const document = {
    id: "66009932-99ce-492b-9777-650b2e695b7a",
    originalFilename: "stored-requirements.txt",
    title: "Requirements",
    version: 1,
  };
  const operationId = "66009932-99ce-492b-9777-650b2e695b7b";
  const retryId = "66009932-99ce-492b-9777-650b2e695b7e";
  const correlationId = "66009932-99ce-492b-9777-650b2e695b7f";
  const backlog = {
    id: "66009932-99ce-492b-9777-650b2e695b7c",
    specificationId: document.id,
    version: 1,
    revision: 1,
    status: "draft",
    publicationState: "none",
  };
  let generated = false;
  let stored = false;
  let retries = 0;
  const uploaded: string[] = [];
  httpClient.defaults.adapter = async (config) => {
    const reply = (status: number, data?: unknown) => ({
      config,
      status,
      data,
      statusText: "",
      headers: new AxiosHeaders(),
    });
    switch (config.url) {
      case "/auth/csrf":
        return reply(200, { headerName: "X-CSRF-Token", token: "fixture" });
      case "/auth/refresh":
        return reply(200, {
          user,
          accessToken: "fixture-token",
          tokenType: "Bearer",
          expiresIn: 900,
        });
      case "/auth/logout":
        return reply(204);
      case "/projects":
        return reply(200, { items: [project], totalPages: 1 });
      case path:
        return reply(200, project);
      case path + "/backlogs":
        return reply(200, {
          items: generated ? [backlog] : [],
          totalPages: Number(generated),
        });
      case collection + "/" + document.id + "/decompositions":
        expect(config.method).toBe("post");
        expect(config.headers.get("Idempotency-Key")).toBeTruthy();
        return reply(202, {
          id: operationId,
          status: "queued",
          stage: "queued",
        });
      case path + "/operations/" + operationId:
        return reply(200, {
          id: operationId,
          status: "failed",
          stage: "failed",
          error: {
            code: "INVALID_PROVIDER_RESPONSE",
            message: "RAW_FIXTURE_RESPONSE_DO_NOT_DISPLAY",
            correlationId,
            retryable: true,
          },
        });
      case path + "/operations/" + operationId + "/retries":
        expect(config.method).toBe("post");
        expect(config.headers.get("Idempotency-Key")).toBeTruthy();
        retries++;
        return reply(202, { id: retryId, status: "queued", stage: "queued" });
      case path + "/operations/" + retryId:
        generated = true;
        return reply(200, {
          id: retryId,
          status: "completed",
          stage: "completed",
        });
      case path + "/backlogs/" + backlog.id:
        return reply(200, {
          ...backlog,
          tasks: [
            {
              id: "66009932-99ce-492b-9777-650b2e695b7d",
              type: "epic",
              title: "Server-generated epic",
              description: null,
              acceptanceCriteria: "The behavior is observable.",
              parentTaskId: null,
              priority: 2,
              sortOrder: 0,
              status: "draft",
            },
          ],
          dependencies: [],
        });
      case collection: {
        expect(config.headers.get("Authorization")).toBe(
          "Bearer fixture-token",
        );
        if (config.method === "get")
          return reply(200, {
            items: stored ? [document] : [],
            totalPages: Number(stored),
          });
        expect(config.method).toBe("post");
        const form = config.data as FormData;
        const file = form.get("file") as File;
        expect(form.get("title")).toBe(file.name);
        uploaded.push(file.name);
        if (file.name === "long.txt") {
          throw new AxiosError(
            "Fixture document too long",
            undefined,
            config,
            undefined,
            reply(413, {
              title: "Payload Too Large",
              status: 413,
              code: "SPECIFICATION_TEXT_TOO_LARGE",
            }),
          );
        }
        stored = true;
        return reply(201, document);
      }
      default:
        throw new Error(`Unexpected fixture request: ${config.url}`);
    }
  };
  try {
    await router.navigate(`${path}/tasks`);
    render(<App />);
    await screen.findByRole("heading", { name: "Project tasks" });
    const picker = screen.getByLabelText("Project document");
    fireEvent.change(picker, {
      target: { files: [new File(["text"], "long.txt")] },
    });
    expect((await screen.findByRole("alert")).textContent).toContain(
      "200,000-character limit",
    );
    expect(
      screen.queryByRole("link", { name: "Decompose into tasks" }),
    ).toBeNull();

    fireEvent.change(picker, {
      target: { files: [new File(["requirement"], "requirements.txt")] },
    });
    expect(
      await screen.findByText("Loaded file: stored-requirements.txt"),
    ).toBeTruthy();
    expect(
      await screen.findByRole("link", { name: "Decompose into tasks" }),
    ).toBeTruthy();
    expect(uploaded).toEqual(["long.txt", "requirements.txt"]);
    expect(generated).toBe(false);
    fireEvent.click(screen.getByRole("link", { name: "Decompose into tasks" }));
    fireEvent.click(
      await screen.findByRole("button", { name: "Start AI decomposition" }),
    );
    expect(
      await screen.findByText(/backlog did not pass validation/i),
    ).toBeTruthy();
    expect(screen.getByText(operationId)).toBeTruthy();
    expect(screen.getByText(correlationId)).toBeTruthy();
    expect(
      screen.queryByText("RAW_FIXTURE_RESPONSE_DO_NOT_DISPLAY"),
    ).toBeNull();
    expect(retries).toBe(0);
    fireEvent.click(
      screen.getByRole("button", { name: "Retry decomposition" }),
    );
    expect(await screen.findByText("Backlog draft created.")).toBeTruthy();
    expect(retries).toBe(1);
    expect(await screen.findByText("Server-generated epic")).toBeTruthy();
  } finally {
    cleanup();
    try {
      await authSession.logout();
    } finally {
      httpClient.defaults.adapter = originalAdapter;
    }
  }
});

it.each([
  ["running", undefined, /Generating and validating the backlog/],
  ["failed", "PROVIDER_REJECTED", /Check for clear, concise requirements/],
  ["failed", "PROVIDER_UNAVAILABLE", /Try again later/],
] as const)(
  "presents a %s decomposition without offering an unauthorized retry",
  async (status, code, message) => {
    const projectId = "cd19b126-cb45-4f64-9a5a-a4346d01a148";
    const operationId = "66009932-99ce-492b-9777-650b2e695b7b";
    const path = `/projects/${projectId}/tasks`;
    const request = vi
      .spyOn(authSession, "request")
      .mockImplementation(async (schema, config) =>
        schema.parse(
          config.url.endsWith(operationId)
            ? {
                id: operationId,
                status,
                stage: status,
                ...(code && {
                  error: {
                    code,
                    message: "RAW_FIXTURE_RESPONSE_DO_NOT_DISPLAY",
                    retryable: false,
                  },
                }),
              }
            : { items: [], totalPages: 0 },
        ),
      );
    const planning = createMemoryRouter(
      [
        {
          element: <Outlet context={{ archived: false }} />,
          children: [
            { path, element: <ServerPlanning projectId={projectId} /> },
          ],
        },
      ],
      { initialEntries: [path + "?operation=" + operationId] },
    );
    try {
      render(
        <QueryClientProvider client={new QueryClient()}>
          <RouterProvider router={planning} />
        </QueryClientProvider>,
      );
      const feedback = await screen.findByText(message);
      expect(
        feedback.closest(
          status === "running" ? '[role="status"]' : '[role="alert"]',
        ),
      ).toBeTruthy();
      expect(
        screen.queryByRole("button", { name: "Retry decomposition" }),
      ).toBeNull();
      expect(
        screen.queryByText("RAW_FIXTURE_RESPONSE_DO_NOT_DISPLAY"),
      ).toBeNull();
    } finally {
      cleanup();
      request.mockRestore();
    }
  },
);
