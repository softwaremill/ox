package ox.flow.csv

import ox.flow.Flow

/** The tuple-shaped parse result, read the way the tests want it.
  *
  * The parsed value is a `Flow` of `(header, rows)` pairs, so these are the two projections the tests reach for. They are test-local on
  * purpose: the main API exposes the nested flow directly, without a wrapper type.
  *
  * The rows are only valid while the pair that carries them is being handled, so each of these consumes the pair in place rather than
  * letting it escape.
  */
extension [H, T](c: Flow[(H, Flow[T])])
  /** The data rows alone, whatever the first record turned out to be. */
  def dropHeader: Flow[T] = c.flatMap((_, rows) => rows)

  /** Every row of every pair, flattened - the same as [[dropHeader]] for a single-pair parse, named for what the tests mean by it. */
  def toFlow: Flow[T] = c.flatMap((_, rows) => rows)

  /** The headers alone, with the rows of each pair drained so the parse still advances. */
  def takeHeader: Flow[H] = c.map((h, rows) => { rows.runDrain(); h })

  /** Applies `f` to the rows of each pair, in place. */
  def onData[U](f: Flow[T] => Flow[U]): Flow[(H, Flow[U])] = c.map((h, rows) => (h, f(rows)))
