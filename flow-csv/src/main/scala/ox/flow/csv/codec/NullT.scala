package ox.flow.csv.codec

/** A cell the format's null string matched.
  *
  * Its own type rather than `Null`, which is below every reference type and so makes `String | Null` the same type as `String`:
  * a cell type could then not say whether a null may appear in it. `NullT` is disjoint from `String`, so `String | NullT` is
  * strictly wider and the distinction survives.
  *
  * A case object rather than an opaque type over `Null`: a reader of a cell has to tell the two apart at runtime, and an opaque
  * type is erased to what it wraps, so the test would answer for the wrong one. The backend yields `null` for such a cell and
  * the parse replaces it with this, which is a pass over each record - what it buys is that every later reading of a cell is an
  * ordinary match rather than a null check behind an extension method.
  */
case object NullT
type NullT = NullT.type
