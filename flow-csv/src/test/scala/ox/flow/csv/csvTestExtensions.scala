package ox.flow.csv

import ox.flow.Flow

/** The parse result read the way the tests want it.
  *
  * A parse yields `(header, rows)` directly now, so these are plain tuple projections - kept because most tests care about one side only,
  * and `_1`/`_2` reads worse at a call site than a name. Test-local on purpose: the main API hands back the tuple without a wrapper.
  *
  * The rows draw from the parse that produced them, so they are valid for as long as the scope that parsed them.
  */
extension [H, T](c: (H, Flow[T]))
  /** The data rows alone, whatever the first record turned out to be. */
  def dropHeader: Flow[T] = c._2

  /** The header alone. An ordinary value, so unlike the rows it may be kept for as long as you like. */
  def takeHeader: H = c._1
