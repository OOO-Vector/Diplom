import { z } from "zod";
import { authSession } from "../../account/authSession";

export const projectPath = (id: string) =>
  "/projects/" + encodeURIComponent(id);
export const sessionSchema = z.object({
  id: z.string().uuid(),
  title: z.string().nullish(),
});
export const citationSchema = z.object({
  sourceId: z.string().uuid(),
  sourceVersionId: z.string().uuid(),
  chunkId: z.string().uuid(),
  title: z.string(),
  excerpt: z.string(),
});
export const messageSchema = z.object({
  id: z.string().uuid(),
  sequence: z.number().int().positive(),
  sender: z.enum(["user", "assistant", "system"]),
  content: z.string(),
  replyToMessageId: z.string().uuid().nullish(),
  operationId: z.string().uuid().nullish(),
  answerStatus: z.enum(["grounded", "insufficient_context"]).nullish(),
  citations: z.array(citationSchema),
});
export const sourceSchema = z.object({
  id: z.string().uuid(),
  sourceType: z
    .enum(["specification", "task", "decision", "manual"])
    .optional(),
  latestVersion: z.object({
    id: z.string().uuid(),
    title: z.string(),
    indexStatus: z.string(),
  }),
});
export const operationSchema = z.object({
  id: z.string().uuid(),
  status: z.enum(["queued", "running", "completed", "failed"]),
  stage: z.string().min(1),
  createdAt: z.string().datetime({ offset: true }).optional(),
  startedAt: z.string().datetime({ offset: true }).nullish(),
  finishedAt: z.string().datetime({ offset: true }).nullish(),
  durationMs: z.number().int().nonnegative().nullish(),
  result: z.string().optional(),
  error: z
    .object({
      code: z.string().optional(),
      message: z.string(),
      retryable: z.boolean(),
      correlationId: z.string().uuid().optional(),
    })
    .optional(),
});
export type ProjectOperation = z.infer<typeof operationSchema>;
export const operationActive = (operation: ProjectOperation) =>
  operation.status === "queued" || operation.status === "running";

export async function listAll<S extends z.ZodType>(
  item: S,
  url: string,
  signal: AbortSignal,
) {
  const schema = z.object({
    items: z.array(item),
    totalPages: z.number().int().nonnegative(),
  });
  const result: z.output<S>[] = [];
  let page = 0;
  let totalPages: number;
  do {
    const response = await authSession.request(schema, {
      url,
      params: { page, size: 100 },
      signal,
    });
    result.push(...response.items);
    totalPages = response.totalPages;
    page++;
  } while (page < totalPages);
  return result;
}
