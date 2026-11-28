package ox.flow.csv

import ox.flow.Flow

/** One name the tests reach for that the hierarchy does not provide under that meaning.
  *
  * A parse is a [[PlainCsvFlow]] and carries `dropHeader`, `takeHeader` and `onData` already, so those are used directly. Only
  * `toFlow` differs: the hierarchy's flattens the header in with the rows, in file order, while the tests mean the rows alone.
  */
object csvTestExtensions:
  extension [T](c: PlainCsvFlow[T])
    /** The data rows alone - the hierarchy's `toFlow` keeps the header, which these tests do not want. */
    def rowsOnly: Flow[T] = c.dropHeader
