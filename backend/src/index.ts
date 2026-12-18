import { handleRequest, runScheduledJobs } from "./app.js";
import type { Env } from "./types.js";

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    return handleRequest(request, env, new Date());
  },

  async scheduled(_controller: ScheduledController, env: Env): Promise<void> {
    await runScheduledJobs(env, new Date());
  },
};
