package ox.flow.csv.codec

/** A cell which matched the format's null string.
  *
  * A dedicated type rather than `Null`: without `-Yexplicit-nulls` (which the library can't enable for its users), `String | Null` is the
  * same type as `String`, so it couldn't tell formats which might produce null cells apart from those which can't. `String | NullT` is
  * always wider than `String`.
  */
case object NullT
type NullT = NullT.type
