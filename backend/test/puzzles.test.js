import test from 'node:test';
import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import postgres from 'postgres';
import handler from '../api/puzzles.js';

async function request(method, query = {}) {
  const result = {};
  const response = {
    setHeader() {},
    status(code) { result.status = code; return this; },
    json(body) { result.body = body; return this; }
  };
  await handler({ method, query }, response);
  return result;
}

test('read-only and validates usernames without contacting the database', async () => {
  assert.equal((await request('POST')).status, 405);
  assert.equal((await request('GET', { usernames: 'invalid.name' })).status, 400);
  assert.equal((await request('GET', { cursor: 'not!valid' })).status, 400);
});

test('catalog returns preferred game and compatible JSON', {
  skip: !process.env.CHESSBLITZ_TEST_POSTGRES_URL
}, async () => {
  const url = process.env.CHESSBLITZ_TEST_POSTGRES_URL;
  assert.ok(['localhost', '127.0.0.1', '[::1]'].includes(new URL(url).hostname));
  process.env.POSTGRES_URL = url;
  process.env.APP_ENV = 'development';
  const sql = postgres(url, { ssl: false, max: 1 });
  const id = randomUUID();
  const user = 'test_' + id.slice(0, 8);
  const fen = 'r1bqkb1r/pppp1ppp/2n2n2/4p2Q/2B1P3/8/PPPP1PPP/RNB1K1NR w KQkq - 4 4';
  try {
    await sql`INSERT INTO chessblitz.source_games
      (game_id,game_url,played_at,pgn,white,black,username,white_result,black_result,time_class,analyzed_at)
      VALUES (${id},'https://www.chess.com/game/test',1700000000,'',${user},'opponent',${user},'win','checkmated','blitz',1)`;
    await sql`INSERT INTO chessblitz.position_analysis
      (game_id,ply,fen,played_move,move_signal_weight,candidate_selection_weight,shallow_best_move,shallow_principal_variation,evaluation_swing_cp)
      VALUES (${id},6,${fen},'h5f7',1,1,'h5f7','h5f7',0)`;
    await sql`INSERT INTO chessblitz.generated_puzzles
      (puzzle_id,game_id,ply,fen,solution_uci,solution_line,mate_in,puzzle_kind,played_at,result,opponent,game_url,explanation)
      VALUES (${id + '|6|FOUND_MATE'},${id},6,${fen},'h5f7','h5f7',1,'FOUND_MATE',1700000000,'Won','opponent',
        'https://www.chess.com/game/test','Verified mate in one')`;
    await sql`INSERT INTO chessblitz.position_analysis
      (game_id,ply,fen,played_move,move_signal_weight,candidate_selection_weight,shallow_best_move,shallow_principal_variation,evaluation_swing_cp)
      VALUES (${id},7,${fen},'h5f7',1,1,'h5f7','h5f7',0)`;
    await sql`INSERT INTO chessblitz.generated_puzzles
      (puzzle_id,game_id,ply,fen,solution_uci,solution_line,mate_in,puzzle_kind,played_at,result,opponent,game_url,explanation)
      VALUES (${id + '|7|FOUND_MATE'},${id},7,${fen},'h5f7','h5f7',1,'FOUND_MATE',1700000000,'Won','opponent',
        'https://www.chess.com/game/test','Verified mate in one')`;
    const defenseFen = 'rnbqkbnr/pppp1ppp/8/4p3/8/5P2/PPPPP1PP/RNBQKBNR w KQkq e6 0 2';
    await sql`INSERT INTO chessblitz.position_analysis
      (game_id,ply,fen,played_move,move_signal_weight,candidate_selection_weight,shallow_best_move,shallow_principal_variation,evaluation_swing_cp)
      VALUES (${id},8,${defenseFen},'g2g4',1,1,'e2e4','e2e4',0)`;
    await sql`INSERT INTO chessblitz.generated_puzzles
      (puzzle_id,game_id,ply,fen,solution_uci,solution_line,mate_in,puzzle_kind,played_at,result,opponent,game_url,explanation)
      VALUES (${id + '|8|AVOID_MATE'},${id},8,${defenseFen},'e2e4','e2e4',NULL,'AVOID_MATE',1700000000,'Lost','opponent',
        'https://www.chess.com/game/test','Prevent immediate mate')`;
    const forkFen = '8/2r3k1/8/8/3N4/8/8/K7 w - - 0 1';
    await sql`INSERT INTO chessblitz.position_analysis
      (game_id,ply,fen,played_move,move_signal_weight,candidate_selection_weight,shallow_best_move,shallow_principal_variation,evaluation_swing_cp)
      VALUES (${id},9,${forkFen},'d4e6',0,0,'d4e6','',0)`;
    await sql`INSERT INTO chessblitz.generated_puzzles
      (puzzle_id,game_id,ply,fen,solution_uci,solution_line,mate_in,puzzle_kind,played_at,result,opponent,game_url,explanation)
      VALUES (${id + '|9|FORK'},${id},9,${forkFen},'d4e6','d4e6',NULL,'FORK',1700000000,'Won','opponent',
        'https://www.chess.com/game/test','Create a fork')`;
    const response = await request('GET', { usernames: user, limit: '1' });
    assert.equal(response.status, 200);
    assert.equal(response.body.puzzles[0].whitePlayer, user);
    assert.equal(response.body.puzzles[0].kind, 'FOUND_MATE');
    assert.deepEqual(response.body.puzzles[0].solutionLine, ['h5f7']);
    assert.equal(response.body.puzzles[0].playedAt, 1700000000);
    assert.equal(response.body.puzzles[0].id, id + '|6|FOUND_MATE');
    assert.ok(response.body.nextCursor);
    const next = await request('GET', { usernames: user, limit: '1', cursor: response.body.nextCursor });
    assert.equal(next.status, 200);
    assert.equal(next.body.puzzles[0].id, id + '|7|FOUND_MATE');
    const defense = await request('GET', { usernames: user, limit: '1', cursor: next.body.nextCursor });
    assert.equal(defense.status, 200);
    assert.equal(defense.body.puzzles[0].kind, 'AVOID_MATE');
    assert.equal(defense.body.puzzles[0].originalMove, 'g2g4');
    assert.equal(defense.body.puzzles[0].mateIn, null);
    assert.deepEqual(defense.body.puzzles[0].solutionLine, ['e2e4']);
    const fork = await request('GET', { usernames: user, limit: '1', cursor: defense.body.nextCursor });
    assert.equal(fork.status, 200);
    assert.equal(fork.body.puzzles[0].kind, 'FORK');
    assert.equal(fork.body.puzzles[0].mateIn, null);
    assert.deepEqual(fork.body.puzzles[0].solutionLine, ['d4e6']);
    assert.equal((await request('GET', { limit: '1' })).status, 200);
  } finally {
    await sql`DELETE FROM chessblitz.source_games WHERE game_id = ${id}`;
    await sql.end();
  }
});
