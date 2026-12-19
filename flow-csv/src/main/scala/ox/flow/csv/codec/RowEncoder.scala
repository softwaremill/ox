package ox.flow.csv.codec

/** Encodes one record into the cells of a CSV row.
  *
  * `In` is the value and `Out` the cells it becomes, as [[RowDecoder]] takes cells and answers with a value. `Out` is
  * `RawRow[String]` for a format with no null string and `RawRow[String | NullT]` for one that defines it: what may appear in a
  * cell is a property of the dialect, so it is stated in the type rather than declared by a marker.
  *
  * Contravariant in `In`, so an encoder written for a wider type prints a narrower one. `Out` is invariant: a null cell is not a
  * refinement a format may ignore but a different way of spelling absence, and a format that cannot write one must not be handed
  * an encoder that does - nor the other way about, since a format with a null string wants it used.
  */
trait RowEncoder[-In, +Out]:
  def encodeRow(value: In): Out

object RowEncoder:
    /** For a format with no null string: every cell is a string. */
    inline given plain: [In] => (mir: scala.deriving.Mirror.ProductOf[In]) => RowEncoder[In, RawRow[String]] & Labelled[In] =
      internal.DerivedRowEncoder[In, String, RawRow[String]](cellAdmitsNull = false)

    /** For a format that defines a null string: a cell may be absent. */
    inline given withNull: [In] => (mir: scala.deriving.Mirror.ProductOf[In]) => RowEncoder[In, RawRow[String | NullT]]  =
      internal.DerivedRowEncoder[In, String | NullT, RawRow[String | NullT]](cellAdmitsNull = true)
