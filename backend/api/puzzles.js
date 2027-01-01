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
  try {
    const db = database();
    const rows = await db`
      SELECT p.puzzle_id AS id, p.game_id AS "gameId", p.fen, p.solution_uci AS "solutionUci",
        p.puzzle_kind AS kind, p.ply, p.played_at AS "playedAt", p.result, p.opponent,
        p.game_url AS "gameUrl", p.explanation, p.solution_line AS "solutionLine", p.mate_in AS "mateIn",
        g.white AS "whitePlayer", g.black AS "blackPlayer", g.time_class AS "timeClass",
        a.played_move AS "originalMove"
      FROM chessblitz.generated_puzzles p
      JOIN chessblitz.source_games g ON p.game_id = g.game_id
      JOIN chessblitz.position_analysis a ON a.game_id = p.game_id AND a.ply = p.ply
      WHERE p.puzzle_kind IN ('MISSED_MATE', 'FOUND_MATE') AND p.mate_in IN (1, 2)
      ORDER BY CASE WHEN lower(g.white) = ANY(string_to_array(${names.join(",")}, ','))
                      OR lower(g.black) = ANY(string_to_array(${names.join(",")}, ',')) THEN 0 ELSE 1 END,
               p.played_at DESC, p.puzzle_id
      LIMIT ${limit}
    `;
    res.setHeader('Cache-Control', 'public, s-maxage=60, stale-while-revalidate=120');
    return res.status(200).json({ puzzles: rows.map(row => ({
      ...row, playedAt: Number(row.playedAt), solutionLine: row.solutionLine.trim().split(/\s+/)
    })) });
  } catch {
    return res.status(503).json({ error: 'Puzzle catalog temporarily unavailable' });
  }
}
