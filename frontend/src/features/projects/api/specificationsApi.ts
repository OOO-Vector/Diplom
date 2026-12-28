import { z } from "zod";
import { authSession } from "../../account/authSession";

const metadata = z.object({
  id: z.string().uuid(),
  originalFilename: z.string().nullable(),
  title: z.string(),
  version: z.number().int().positive(),
});
const list = z.object({
  items: z.array(metadata),
  totalPages: z.number().int().nonnegative(),
});

const path = (projectId: string) =>
  `/projects/${encodeURIComponent(projectId)}/specifications`;

export const specificationsApi = {
  async latest(projectId: string, signal: AbortSignal) {
    const items: z.infer<typeof metadata>[] = [];
    for (let page = 0, pages = 1; page < pages; page++) {
      const response = await authSession.request(list, {
        url: path(projectId),
        params: { page, size: 100 },
        signal,
      });
      pages = response.totalPages;
      items.push(...response.items);
    }
    return items.map(({ id, originalFilename, title, version }) => ({
      id,
      name: originalFilename ?? title,
      version,
    }));
  },
  async upload(projectId: string, file: File, signal: AbortSignal) {
    const type = /\.pdf$/i.test(file.name) ? "application/pdf" : "text/plain";
    const title = Array.from(file.name.replace(/\p{Cc}/gu, "_").trim())
      .slice(0, 200)
      .join("");
    const data = new FormData();
    data.append("file", file.slice(0, file.size, type), file.name);
    data.append("title", title);
    const saved = await authSession.request(metadata, {
      url: path(projectId),
      method: "POST",
      data,
      signal,
    });
    return {
      id: saved.id,
      name: saved.originalFilename ?? saved.title,
      version: saved.version,
    };
  },
  async source(projectId: string, id: string, signal: AbortSignal) {
    const url = `${path(projectId)}/${encodeURIComponent(id)}`;
    const { originalFilename, title } = await authSession.request(metadata, {
      url,
      signal,
    });
    const text = await authSession.request(z.string(), {
      url: `${url}/text`,
      responseType: "text",
      headers: { Accept: "text/plain" },
      signal,
    });
    return { text, name: originalFilename ?? title };
  },
};
