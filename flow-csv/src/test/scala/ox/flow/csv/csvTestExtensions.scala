package ox.flow.csv

import ox.flow.Flow

/** The projections the tests read a parse with, over the two operations the API carries.
  *
  * `transform` and `toFlow` are the whole of what a [[HeadedOptCsvFlow]] offers, so these are defined in terms of them. `transform` is
  * endo, so the row type cannot change through it - a test that needs a different row type goes out through `toFlow` and builds a new
  * flow from what comes back.
  */
object csvTestExtensions:
  extension [T](c: HeadedOptCsvFlow[T])
    /** The data rows alone, whatever the first record turned out to be. */
    def dropHeader: Flow[T] = c.toFlow.collect { case t if !t.isInstanceOf[Header] => t.asInstanceOf[T] }

    /** Every row, flattened - the same as [[dropHeader]], named for what some tests mean by it. */
    def rowsOnly: Flow[T] = dropHeader

    /** The header, with the rows drained so the parse still advances.
      *
      * Neither `transform` nor `toFlow` can carry this: `transform` is endo in the row type, so a header cannot be put among the
      * rows, and `toFlow` emits nothing where there is no header, so it cannot tell a headerless stream from one whose header was
      * dropped. The backing is read directly instead, which these tests may do and callers outside the module may not.
      */
    def takeHeader: Flow[Option[Header]] = HeadedOptCsvFlow.unsafeValue(c).map((h, rows) => { rows.runDrain(); h })

    /** Applies `f` to the rows, in place, keeping the row type. */
    def onData(f: Flow[T] => Flow[T]): HeadedOptCsvFlow[T] = c.transform((h, rows) => (h, f(rows)))
