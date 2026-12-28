import { z } from "zod";

const uuid = z.string().uuid();
export const taskType = z.enum(["epic", "story", "task"]);
export const taskSchema = z.object({
  id: uuid,
  type: taskType,
  title: z.string(),
  description: z.string().nullable(),
  acceptanceCriteria: z.string().nullable(),
  parentTaskId: uuid.nullable(),
  priority: z.number().int(),
  sortOrder: z.number().int(),
  status: z.string(),
});
export const backlogSummary = z.object({
  id: uuid,
  specificationId: uuid,
  version: z.number().int(),
  revision: z.number().int(),
  status: z.enum(["draft", "approved", "published", "rejected"]),
  publicationState: z.enum(["none", "pending", "partial", "complete"]),
});
export const backlogDetail = backlogSummary.extend({
  tasks: z.array(taskSchema),
  dependencies: z.array(
    z.object({ blockingTaskId: uuid, blockedTaskId: uuid }),
  ),
});

export type BacklogTask = z.infer<typeof taskSchema>;
export type ServerBacklog = z.infer<typeof backlogDetail>;
