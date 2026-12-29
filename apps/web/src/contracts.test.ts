import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import type {
  AnimeDetailResponse,
  DanmakuBucketResponse,
  DanmakuWsInboundFrame,
  DanmakuWsOutboundFrame,
  LeaveWatchPartyResponse,
  PopularResponse,
  ProgressConflictResponse,
  WatchPartyInboundFrame,
  WatchPartyOutboundFrame,
} from '@kirastream/shared-types';

const REPO_ROOT = resolve(__dirname, '../../..');

function readRepoFile(relPath: string): string {
  return readFileSync(resolve(REPO_ROOT, relPath), 'utf8');
}

function parseOpenApiRoutes(yamlText: string): Map<string, Set<string>> {
  const routes = new Map<string, Set<string>>();
  let inPaths = false;
  let currentPath = '';
  for (const line of yamlText.split('\n')) {
    if (/^paths:\s*$/.test(line)) {
      inPaths = true;
      continue;
    }
    if (inPaths && /^\S/.test(line)) {
      inPaths = false;
      continue;
    }
    if (!inPaths) continue;
    const pathMatch = /^  (\/[^:\s]+):\s*$/.exec(line);
    if (pathMatch) {
      currentPath = pathMatch[1];
      routes.set(currentPath, new Set());
      continue;
    }
    const methodMatch = /^    (get|post|put|delete|patch):\s*$/.exec(line);
    if (methodMatch && currentPath) {
      routes.get(currentPath)?.add(methodMatch[1].toUpperCase());
    }
  }
  return routes;
}

function parseOpenApiSchemas(yamlText: string): Map<string, Set<string>> {
  const schemas = new Map<string, Set<string>>();
  let inSchemas = false;
  let currentSchema = '';
  let inProperties = false;
  for (const line of yamlText.split('\n')) {
    if (/^  schemas:\s*$/.test(line)) {
      inSchemas = true;
      continue;
    }
    if (inSchemas && /^(?:  \S|\S)/.test(line)) {
      inSchemas = false;
      continue;
    }
    if (!inSchemas) continue;
    const schemaMatch = /^    ([A-Za-z0-9_]+):\s*$/.exec(line);
    if (schemaMatch) {
      currentSchema = schemaMatch[1];
      schemas.set(currentSchema, new Set());
      inProperties = false;
      continue;
    }
    if (/^      properties:\s*$/.test(line)) {
      inProperties = true;
      continue;
    }
    if (inProperties && /^      \S/.test(line)) {
      inProperties = false;
      continue;
    }
    const propMatch = /^        ([A-Za-z0-9_]+):\s*$/.exec(line);
    if (inProperties && propMatch && currentSchema) {
      schemas.get(currentSchema)?.add(propMatch[1]);
    }
  }
  return schemas;
}

function extractGoStructJsonFields(goSource: string, structName: string): Set<string> {
  const pattern = new RegExp(`type\\s+${structName}\\s+struct\\s*\\{([\\s\\S]*?)\\n\\}`);
  const match = pattern.exec(goSource);
  if (!match) {
    throw new Error(`Go struct ${structName} not found`);
  }
  const fields = new Set<string>();
  for (const tagMatch of match[1].matchAll(/`json:"([^"]+)"`/g)) {
    const rawName = tagMatch[1].split(',')[0];
    if (rawName && rawName !== '-') {
      fields.add(rawName);
    }
  }
  return fields;
}

function extractTsInterfaceFields(tsSource: string, name: string): Set<string> {
  const ifacePattern = new RegExp(`export\\s+interface\\s+${name}\\s*\\{([\\s\\S]*?)\\n\\}`);
  const ifaceMatch = ifacePattern.exec(tsSource);
  if (ifaceMatch) {
    const fields = new Set<string>();
    for (const line of ifaceMatch[1].split('\n')) {
      const prop = /^\s*([A-Za-z0-9_]+)\??\s*:/.exec(line);
      if (prop) fields.add(prop[1]);
    }
    return fields;
  }
  const unionPattern = new RegExp(`export\\s+type\\s+${name}\\s*=([\\s\\S]*?)(?:\\n\\n|export\\s|$)`);
  const unionMatch = unionPattern.exec(tsSource);
  if (!unionMatch) {
    throw new Error(`TS contract ${name} not found`);
  }
  const fields = new Set<string>();
  for (const prop of unionMatch[1].matchAll(/([A-Za-z0-9_]+)\??\s*:/g)) {
    fields.add(prop[1]);
  }
  return fields;
}

describe('V-1.a: Tri-party contract alignment (OpenAPI <-> shared-types <-> Go JSON tags)', () => {
  const openApiText = readRepoFile('docs/api/openapi.yaml');
  const sharedTypesText = readRepoFile('packages/shared-types/src/index.ts');
  const goCatalogTransport = readRepoFile('services/api/internal/transport/catalog_handler.go');
  const goCatalogDomain = readRepoFile('services/api/internal/domain/catalog.go');
  const goDanmakuTransport = readRepoFile('services/api/internal/transport/danmaku_handler.go');
  const goDanmakuHub = readRepoFile('services/api/internal/transport/danmaku_hub.go');
  const goDanmakuDomain = readRepoFile('services/api/internal/domain/danmaku.go');
  const goAiTransport = readRepoFile('services/api/internal/transport/ai_handler.go');
  const goSyncTransport = readRepoFile('services/api/internal/transport/sync_handler.go');
  const goSyncDomain = readRepoFile('services/api/internal/domain/sync.go');
  const goWatchParty = readRepoFile('services/api/internal/transport/watch_party_hub.go');

  it('documents all 11 Web MVP routes and required query parameters in docs/api/openapi.yaml', () => {
    const routes = parseOpenApiRoutes(openApiText);

    const requiredOperations: Array<[string, string]> = [
      ['/api/v1/catalog/calendar', 'GET'],
      ['/api/v1/catalog/popular', 'GET'],
      ['/api/v1/catalog/animes/{bgmId}', 'GET'],
      ['/api/v1/catalog/animes/{bgmId}/relations', 'GET'],
      ['/api/v1/catalog/animes/{bgmId}/characters', 'GET'],
      ['/api/v1/catalog/search', 'GET'],
      ['/api/v1/danmaku/{episodeId}', 'GET'],
      ['/api/v1/danmaku/{episodeId}', 'POST'],
      ['/api/v1/danmaku/{episodeId}/heatmap', 'GET'],
      ['/api/v1/ws/danmaku/{episodeId}', 'GET'],
      ['/api/v1/ai/recommend', 'POST'],
      ['/api/v1/sync/progress/{episodeId}', 'GET'],
      ['/api/v1/sync/progress/{episodeId}', 'PUT'],
      ['/api/v1/sync/history', 'GET'],
      ['/api/v1/watch-party/rooms', 'POST'],
      ['/api/v1/watch-party/rooms/{code}', 'GET'],
      ['/api/v1/watch-party/rooms/{code}/leave', 'POST'],
      ['/api/v1/watch-party/join', 'GET'],
      ['/api/v1/watch-party/ws', 'GET'],
    ];

    for (const [path, method] of requiredOperations) {
      expect(routes.get(path)?.has(method), `${method} ${path} missing in openapi.yaml`).toBe(true);
    }

    expect(openApiText).toContain('name: year');
    expect(openApiText).toContain('name: season');
    expect(openApiText).toContain('name: all');
    expect(openApiText).toContain('name: dandanEpisodeId');
    expect(openApiText).toContain('name: clientId');
  });

  it('keeps Go JSON tags, OpenAPI schemas, and @kirastream/shared-types fields strictly synchronized', () => {
    const schemas = parseOpenApiSchemas(openApiText);

    const mappings: Array<{
      goSource: string;
      goStruct: string;
      openApiSchema: string;
      tsName: string;
    }> = [
      {
        goSource: goCatalogTransport,
        goStruct: 'PopularResponse',
        openApiSchema: 'PopularResponse',
        tsName: 'PopularResponse',
      },
      {
        goSource: goCatalogDomain,
        goStruct: 'AnimeDetail',
        openApiSchema: 'AnimeDetailResponse',
        tsName: 'AnimeDetailResponse',
      },
      {
        goSource: goDanmakuDomain,
        goStruct: 'DanmakuItem',
        openApiSchema: 'DanmakuItem',
        tsName: 'DanmakuItem',
      },
      {
        goSource: goDanmakuTransport,
        goStruct: 'DanmakuBucketResponse',
        openApiSchema: 'DanmakuBucketResponse',
        tsName: 'DanmakuBucketResponse',
      },
      {
        goSource: goDanmakuHub,
        goStruct: 'SyncControlPayload',
        openApiSchema: 'SyncControlPayload',
        tsName: 'SyncControlPayload',
      },
      {
        goSource: goDanmakuHub,
        goStruct: 'wsInboundFrame',
        openApiSchema: 'DanmakuWsInboundFrame',
        tsName: 'DanmakuWsInboundFrame',
      },
      {
        goSource: goDanmakuHub,
        goStruct: 'wsOutboundFrame',
        openApiSchema: 'DanmakuWsOutboundFrame',
        tsName: 'DanmakuWsOutboundFrame',
      },
      {
        goSource: goAiTransport,
        goStruct: 'AiRecommendRequest',
        openApiSchema: 'AiRecommendRequest',
        tsName: 'AiRecommendRequest',
      },
      {
        goSource: goAiTransport,
        goStruct: 'AiRecommendResponse',
        openApiSchema: 'AiRecommendResponse',
        tsName: 'AiRecommendResponse',
      },
      {
        goSource: goSyncDomain,
        goStruct: 'WatchProgress',
        openApiSchema: 'WatchProgressItem',
        tsName: 'WatchProgressItem',
      },
      {
        goSource: goSyncDomain,
        goStruct: 'UpsertProgressInput',
        openApiSchema: 'UpsertProgressRequest',
        tsName: 'UpsertProgressRequest',
      },
      {
        goSource: goSyncTransport,
        goStruct: 'ProgressConflictResponse',
        openApiSchema: 'ProgressConflictResponse',
        tsName: 'ProgressConflictResponse',
      },
      {
        goSource: goSyncTransport,
        goStruct: 'WatchHistoryResponse',
        openApiSchema: 'WatchHistoryResponse',
        tsName: 'WatchHistoryResponse',
      },
      {
        goSource: goWatchParty,
        goStruct: 'WatchPartyChatMessage',
        openApiSchema: 'WatchPartyChatMessage',
        tsName: 'WatchPartyChatMessage',
      },
      {
        goSource: goWatchParty,
        goStruct: 'WatchPartyRoomView',
        openApiSchema: 'WatchPartyRoomView',
        tsName: 'WatchPartyRoomView',
      },
      {
        goSource: goWatchParty,
        goStruct: 'CreateWatchPartyRequest',
        openApiSchema: 'CreateWatchPartyRequest',
        tsName: 'CreateWatchPartyRequest',
      },
      {
        goSource: goWatchParty,
        goStruct: 'CreateWatchPartyResponse',
        openApiSchema: 'CreateWatchPartyResponse',
        tsName: 'CreateWatchPartyResponse',
      },
      {
        goSource: goWatchParty,
        goStruct: 'watchPartyInbound',
        openApiSchema: 'WatchPartyInboundFrame',
        tsName: 'WatchPartyInboundFrame',
      },
      {
        goSource: goWatchParty,
        goStruct: 'watchPartyOutbound',
        openApiSchema: 'WatchPartyOutboundFrame',
        tsName: 'WatchPartyOutboundFrame',
      },
    ];

    for (const m of mappings) {
      const goFields = [...extractGoStructJsonFields(m.goSource, m.goStruct)].sort();
      const openApiFields = [...(schemas.get(m.openApiSchema) ?? [])].sort();
      const tsFields = [...extractTsInterfaceFields(sharedTypesText, m.tsName)].sort();
      expect(openApiFields, `OpenAPI ${m.openApiSchema} vs Go ${m.goStruct}`).toEqual(goFields);
      expect(tsFields, `shared-types ${m.tsName} vs Go ${m.goStruct}`).toEqual(goFields);
    }

    // LeaveWatchPartyResponse is serialized via map[string]any{"roomCode": code, "destroyed": destroyed}
    const leaveOpenApi = [...(schemas.get('LeaveWatchPartyResponse') ?? [])].sort();
    const leaveTs = [...extractTsInterfaceFields(sharedTypesText, 'LeaveWatchPartyResponse')].sort();
    expect(leaveOpenApi).toEqual(['destroyed', 'roomCode']);
    expect(leaveTs).toEqual(['destroyed', 'roomCode']);
    expect(goWatchParty).toContain('"roomCode": code, "destroyed": destroyed');
  });
});

describe('V-2.a: Contract payload boundary & WS frame parsing', () => {
  it('parses negative external danmaku IDs, >32-bit snowflake IDs, bucket:-1, optional aliases/source, 409 conflict, and both WS frame shapes', () => {
    const rawPopular: Omit<PopularResponse, 'items'> & { items: PopularResponse['items'] | null } = {
      sort: 'heat',
      tag: '',
      items: null,
      limit: 20,
      offset: 0,
      hasMore: false,
    };
    const normalizedPopular: PopularResponse = {
      ...rawPopular,
      items: rawPopular.items ?? [],
    };
    expect(normalizedPopular.items).toEqual([]);

    const detailWithAliases: AnimeDetailResponse = {
      anime: {
        bgmId: 400602,
        title: 'Sousou no Frieren',
        titleCn: '葬送的芙莉莲',
        coverUrl: 'https://proxy.redverse.top/img/pic/cover/l/13/c5/400602_ZI8Yg.jpg',
        airWeekday: 5,
        airDate: '2023-09-29',
        rating: 8.6,
        ratingCount: 15000,
      },
      aliases: ['Frieren: Beyond Journey\'s End'],
      summary: 'Summary',
      tags: ['奇幻'],
      episodes: [],
      officialSites: [],
      demoStreamUrl: 'https://example.com/demo.mp4',
    };
    const detailWithoutAliases: AnimeDetailResponse = {
      ...detailWithAliases,
      aliases: undefined,
    };
    expect(detailWithAliases.aliases).toHaveLength(1);
    expect(detailWithoutAliases.aliases).toBeUndefined();

    const danmakuFull: DanmakuBucketResponse = {
      episodeId: 40060201,
      bucket: -1,
      bucketSizeMs: 180000,
      items: [
        {
          id: -123456,
          episodeId: 40060201,
          timeMs: 12000,
          timeBucket: 0,
          mode: 1,
          color: '#FFFFFF',
          content: 'external dandanplay',
          senderName: 'dandan',
          source: 'dandanplay',
          isSpoiler: false,
          createdAt: '2026-12-26T00:00:00Z',
        },
        {
          id: 1840000000000000,
          episodeId: 40060201,
          timeMs: 15000,
          timeBucket: 0,
          mode: 2,
          color: '#38BDF8',
          content: 'local snowflake',
          senderName: 'web',
          isSpoiler: false,
          createdAt: '2026-12-26T00:00:01Z',
        },
      ],
    };
    expect(danmakuFull.bucket).toBe(-1);
    expect(danmakuFull.items[0].id).toBe(-123456);
    expect(danmakuFull.items[1].id).toBe(1840000000000000);
    expect(Number.isSafeInteger(danmakuFull.items[1].id)).toBe(true);

    const conflict: ProgressConflictResponse = {
      code: 'VERSION_CONFLICT',
      message: 'optimistic lock conflict',
      latest: {
        profileId: 'ks_abcdef1234567890',
        episodeId: 40060201,
        positionMs: 120000,
        durationMs: 1440000,
        deviceName: 'Android',
        version: 3,
        updatedAt: '2026-12-26T00:00:02Z',
      },
    };
    expect(conflict.latest.version).toBe(3);

    const leaveResp: LeaveWatchPartyResponse = { roomCode: 'ABC123', destroyed: true };
    expect(leaveResp.destroyed).toBe(true);

    // Nested Danmaku WS frame vs Flat WatchParty WS frame (including explicit "leave")
    const dmInbound: DanmakuWsInboundFrame = {
      type: 'send_danmaku',
      payload: { timeMs: 5000, mode: 1, color: '#FFFFFF', content: 'hello', senderName: 'Web' },
    };
    const dmOutbound: DanmakuWsOutboundFrame = {
      type: 'room_stats',
      onlineCount: 42,
    };
    const wpLeave: WatchPartyInboundFrame = { type: 'leave' };
    const wpSync: WatchPartyInboundFrame = { type: 'sync', action: 'seek', positionMs: 32000 };
    const wpChat: WatchPartyInboundFrame = { type: 'chat', content: 'hi' };
    const wpOutbound: WatchPartyOutboundFrame = {
      type: 'presence',
      onlineCount: 2,
      members: ['Alice', 'Bob'],
    };

    expect(dmInbound.payload?.content).toBe('hello');
    expect(dmOutbound.onlineCount).toBe(42);
    expect(wpLeave.type).toBe('leave');
    expect(wpSync.positionMs).toBe(32000);
    expect(wpChat.content).toBe('hi');
    expect(wpOutbound.members).toEqual(['Alice', 'Bob']);
  });
});
