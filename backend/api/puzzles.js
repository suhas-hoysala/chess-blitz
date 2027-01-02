import postgres from 'postgres';

let sql;
function database() {
  if (sql) return sql;
  const url = process.env.POSTGRES_URL;
  if (!url) throw new Error('Missing POSTGRES_URL');
  const local = ['localhost', '127.0.0.1', '[::1]'].includes(new URL(url).hostname);
  const production = process.env.APP_ENV === 'production' ||
    (process.env.VERCEL === '1' && process.env.NODE_ENV === 'production');
  if (!production && !local) throw new Error('Remote database blocked in local development');
  sql = postgres(url, { ssl: local ? false : 'require', max: 1, idle_timeout: 20, connect_timeout: 8 });
  return sql;
}

export default async function handler(req, res) {
  if (req.method !== 'GET') {
    res.setHeader('Allow', 'GET');
    return res.status(405).json({ error: 'Method not allowed' });
  }
  const names = String(req.query.usernames ?? '').toLowerCase().split(/[\s,;]+/).filter(Boolean);
  if (names.length > 20 || names.some(n => !/^[a-z0-9_-]{1,25}$/.test(n))) {
    return res.status(400).json({ error: 'Invalid usernames' });
  }
  const parsed = Number(req.query.limit ?? 100);
  const limit = Number.isSafeInteger(parsed) ? Math.max(1, Math.min(500, parsed)) : 100;
  let cursor = null;
  if (req.query.cursor != null) {
    try {
      const encoded = String(req.query.cursor);
      if (encoded.length > 4096 || !/^[A-Za-z0-9_-]+$/.test(encoded)) throw new Error('Invalid cursor');
      cursor = JSON.parse(Buffer.from(encoded, 'base64url').toString('utf8'));
      if (![0, 1].includes(cursor.priority) || !Number.isSafeInteger(cursor.playedAt)
          || typeof cursor.id !== 'string' || !cursor.id || cursor.id.length > 2048) {
        throw new Error('Invalid cursor');
      }
    } catch {
      return res.status(400).json({ error: 'Invalid cursor' });
    }
  }
  try {
    const db = database();
    const rows = await db`
      WITH catalog AS (
      SELECT p.puzzle_id AS id, p.game_id AS "gameId", p.fen, p.solution_uci AS "solutionUci",
        p.puzzle_kind AS kind, p.ply, p.played_at AS "playedAt", p.result, p.opponent,
        p.game_url AS "gameUrl", p.explanation, p.solution_line AS "solutionLine", p.mate_in AS "mateIn",
        g.white AS "whitePlayer", g.black AS "blackPlayer", g.time_class AS "timeClass",
        a.played_move AS "originalMove",
        CASE WHEN lower(g.white) = ANY(string_to_array(${names.join(",")}, ','))
          OR lower(g.black) = ANY(string_to_array(${names.join(",")}, ',')) THEN 0 ELSE 1 END AS priority
      FROM chessblitz.generated_puzzles p
      JOIN chessblitz.source_games g ON p.game_id = g.game_id
      JOIN chessblitz.position_analysis a ON a.game_id = p.game_id AND a.ply = p.ply
      WHERE (p.puzzle_kind IN ('MISSED_MATE', 'FOUND_MATE') AND p.mate_in IN (1, 2))
         OR (p.puzzle_kind IN ('AVOID_MATE', 'AVOID_STALEMATE', 'FORK', 'PIN', 'SKEWER',
           'DISCOVERED_ATTACK', 'DISCOVERED_CHECK', 'DOUBLE_CHECK', 'FORCED_DRAW') AND p.mate_in IS NULL)
      )
      SELECT * FROM catalog
      WHERE ${cursor == null} OR priority > ${cursor?.priority ?? 0}
         OR (priority = ${cursor?.priority ?? 0} AND "playedAt" < ${cursor?.playedAt ?? 0})
         OR (priority = ${cursor?.priority ?? 0} AND "playedAt" = ${cursor?.playedAt ?? 0}
             AND id > ${cursor?.id ?? ''})
      ORDER BY priority, "playedAt" DESC, id
      LIMIT ${limit + 1}
    `;
    const page = rows.slice(0, limit);
    const last = page.at(-1);
    const nextCursor = rows.length > limit
      ? Buffer.from(JSON.stringify({ priority: last.priority, playedAt: Number(last.playedAt), id: last.id }))
          .toString('base64url')
      : null;
    res.setHeader('Cache-Control', 'public, s-maxage=60, stale-while-revalidate=120');
    return res.status(200).json({ puzzles: page.map(({ priority, ...row }) => ({
      ...row, playedAt: Number(row.playedAt), solutionLine: row.solutionLine.trim().split(/\s+/)
    })), nextCursor });
  } catch {
    return res.status(503).json({ error: 'Puzzle catalog temporarily unavailable' });
  }
}
