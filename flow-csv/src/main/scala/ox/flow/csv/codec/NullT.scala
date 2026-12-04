package ox.flow.csv.codec

/** A cell the format's null string matched.
  *
  * Its own type rather than `Null`, which is below every reference type and so makes `String | Null` the same type as `String`:
  * a cell type could then not say whether a null may appear in it. `NullT` is disjoint from `String`, so `String | NullT` is
  * strictly wider and the distinction survives.
  *
  * Bounded below by `Null`, so a `null` is one without a conversion, while the opacity keeps `NullT` from being known to be
  * `Null` outside this module - which is what stops the union collapsing again.
  */
opaque type NullT >: Null = Null

object NullT:
  /** The one value, for a cell a format writes as its null string. */
  val nullCell: NullT = null

  extension (cell: NullT) def isNull: Boolean = true

  /** Narrows a cell that is not the null one, for the module's own reading of a row. */
  extension (cell: String | NullT)
    private[csv] def isNullCell: Boolean = cell == null
    private[csv] def asString: String = cell match
      case s: String => s
      case _         => throw IllegalStateException("asString on a null cell")
