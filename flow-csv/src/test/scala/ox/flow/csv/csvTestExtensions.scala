package ox.flow.csv

import ox.flow.Flow
import ox.flow.csv.format.CsvFlow

/** The parse result, read the way the tests want it.
  *
  * The parsed value is a `Flow` of `(header, rows)` pairs whose rows are an inert [[CsvFlow]], so these are the two projections the
  * tests reach for. They are test-local on purpose: the main API exposes the nested flow directly, without a wrapper type.
  *
  * The rows are only valid while the pair that carries them is being handled, so each of these consumes the pair in place rather than
  * letting it escape.
  *
  * They live in an object rather than at package level so they cannot shadow the [[AnyCsvFlow]] hierarchy's own operations, which are
  * extensions in this same package: import them where a test wants the raw pair shape.
  */
object csvTestExtensions:
  extension [H, T](c: Flow[(H, CsvFlow[T])])
    /** The data rows alone, whatever the first record turned out to be. */
    def dropHeader: Flow[T] = c.flatMap((_, rows) => rows.underlying)

    /** Every row of every pair, flattened - the same as [[dropHeader]] for a single-pair parse, named for what the tests mean by it. */
    def toFlow: Flow[T] = dropHeader

    /** The headers alone, with the rows of each pair drained so the parse still advances. */
    def takeHeader: Flow[H] = c.map((h, rows) => { rows.underlying.runDrain(); h })

    /** Applies `f` to the rows of each pair, in place. */
    def onData[U](f: Flow[T] => Flow[U]): Flow[(H, CsvFlow[U])] = c.map((h, rows) => (h, rows.transform(f)))
