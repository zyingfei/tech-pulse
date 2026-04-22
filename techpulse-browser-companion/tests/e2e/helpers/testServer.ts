import { once } from 'node:events';
import { createServer, type IncomingHttpHeaders, type ServerResponse } from 'node:http';
import { readFile } from 'node:fs/promises';
import type { Socket } from 'node:net';

export interface RecordedRequest {
  method: string;
  path: string;
  headers: IncomingHttpHeaders;
  body: unknown;
  rawBody: string;
}

export interface TestServer {
  baseUrl: string;
  requests: RecordedRequest[];
  close(): Promise<void>;
  waitForRequest(
    matcher: string | ((request: RecordedRequest) => boolean),
    timeoutMs?: number,
  ): Promise<RecordedRequest>;
}

const jsonResponse = (response: ServerResponse, statusCode: number, body: unknown) => {
  response.writeHead(statusCode, {
    'content-type': 'application/json; charset=utf-8',
  });
  response.end(JSON.stringify(body));
};

const textResponse = (
  response: ServerResponse,
  statusCode: number,
  body: string,
  contentType = 'text/plain; charset=utf-8',
) => {
  response.writeHead(statusCode, {
    'content-type': contentType,
  });
  response.end(body);
};

const createMatcher = (
  matcher: string | ((request: RecordedRequest) => boolean),
): ((request: RecordedRequest) => boolean) => {
  if (typeof matcher === 'function') {
    return matcher;
  }
  return (request) => request.path === matcher;
};

const startServer = async (
  port: number,
  handler: (request: RecordedRequest, response: ServerResponse) => void,
): Promise<TestServer> => {
  const requests: RecordedRequest[] = [];
  const listeners = new Set<(request: RecordedRequest) => void>();
  const sockets = new Set<Socket>();
  const baseUrl = `http://127.0.0.1:${port}`;

  const server = createServer(async (request, response) => {
    let rawBody = '';
    for await (const chunk of request) {
      rawBody += chunk.toString();
    }

    let body: unknown = null;
    if (rawBody.length > 0) {
      try {
        body = JSON.parse(rawBody);
      } catch {
        body = rawBody;
      }
    }

    const record: RecordedRequest = {
      method: request.method ?? 'GET',
      path: new URL(request.url ?? '/', baseUrl).pathname,
      headers: request.headers,
      body,
      rawBody,
    };

    requests.push(record);
    for (const listener of listeners) {
      listener(record);
    }

    handler(record, response);
  });

  server.on('connection', (socket) => {
    sockets.add(socket);
    socket.on('close', () => {
      sockets.delete(socket);
    });
  });

  server.listen(port, '127.0.0.1');
  await once(server, 'listening');

  return {
    baseUrl,
    requests,
    async close() {
      server.close();
      for (const socket of sockets) {
        socket.destroy();
      }
      await once(server, 'close');
    },
    waitForRequest(matcher, timeoutMs = 15_000) {
      const matches = createMatcher(matcher);
      const existing = requests.find(matches);
      if (existing) {
        return Promise.resolve(existing);
      }

      return new Promise((resolve, reject) => {
        const timeout = setTimeout(() => {
          listeners.delete(handleRequest);
          reject(new Error(`Timed out waiting for request after ${timeoutMs}ms`));
        }, timeoutMs);

        const handleRequest = (request: RecordedRequest) => {
          if (!matches(request)) {
            return;
          }
          clearTimeout(timeout);
          listeners.delete(handleRequest);
          resolve(request);
        };

        listeners.add(handleRequest);
      });
    },
  };
};

export const startTechArticleServer = async (port: number): Promise<TestServer> => {
  const html = await readFile(new URL('../fixtures/tech-article.html', import.meta.url), 'utf8');

  return startServer(port, (request, response) => {
    if (request.path === '/' || request.path === '/article') {
      textResponse(response, 200, html, 'text/html; charset=utf-8');
      return;
    }
    textResponse(response, 404, 'Not found');
  });
};

export const startStubBackendServer = async (
  port: number,
  backendBaseUrl: string,
): Promise<TestServer> => {
  const sampleResponse = JSON.parse(
    await readFile(new URL('../../../fixtures/sampleAnnotationResponse.json', import.meta.url), 'utf8'),
  );

  return startServer(port, (request, response) => {
    if (request.path === '/api/browser/config') {
      jsonResponse(response, 200, {
        backendBaseUrl,
        backendHostPatterns: [`${backendBaseUrl}/*`],
        userExcludedDomains: [],
        extractionDefaults: {
          visibleTextMaxChars: 40_000,
          selectedTextMaxChars: 5_000,
          headingsMaxCount: 50,
          linksMaxCount: 100,
        },
        features: {
          debug: false,
        },
      });
      return;
    }

    if (request.path === '/api/browser/annotate-page') {
      jsonResponse(response, 200, sampleResponse);
      return;
    }

    if (request.path === '/api/browser/events:batch') {
      const events = Array.isArray((request.body as { events?: unknown[] } | null)?.events)
        ? (request.body as { events: unknown[] }).events.length
        : 0;
      jsonResponse(response, 200, {
        accepted: events,
        rejected: [],
      });
      return;
    }

    textResponse(response, 404, 'Not found');
  });
};
