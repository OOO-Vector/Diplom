import { useRef } from "react";
import { useMutation, useQuery } from "@tanstack/react-query";
import { authSession } from "../../account/authSession";
import { operationActive, operationSchema } from "./projectMemoryApi";

export function useProjectOperation(
  project: string,
  operationId: string | null,
) {
  const url = project + "/operations/" + operationId;
  return useQuery({
    queryKey: [url],
    enabled: Boolean(operationId),
    queryFn: ({ signal }) =>
      authSession.request(operationSchema, { url, signal }),
    refetchInterval: ({ state }) =>
      state.data && operationActive(state.data) ? 1500 : false,
  });
}

export function useOperationSubmission(onAccepted: (id: string) => void) {
  const previous = useRef<{ payload: string; key: string }>();
  return useMutation({
    mutationFn: ({
      url,
      data,
      revision,
    }: {
      url: string;
      data?: unknown;
      revision?: number;
    }) => {
      const payload = JSON.stringify({ url, data, revision });
      if (previous.current?.payload !== payload) {
        previous.current = { payload, key: crypto.randomUUID() };
      }
      return authSession.request(operationSchema, {
        url,
        method: "POST",
        data,
        headers: {
          "Idempotency-Key": previous.current.key,
          ...(revision === undefined
            ? {}
            : { "If-Match": '"' + revision + '"' }),
        },
      });
    },
    onSuccess: ({ id }) => {
      previous.current = undefined;
      onAccepted(id);
    },
  });
}
