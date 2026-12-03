package ox.flow.csv.codec

/** Encodes one record into the cells of a CSV row.
  *
  * `In` is the value and `Out` the cells it becomes, as [[CsvRowDecoder]] takes cells and answers with a value. `Out` is
  * `IArray[String]` for a format with no null string and `IArray[String | NullT]` for one that defines it: what may appear in a
  * cell is a property of the dialect, so it is stated in the type rather than declared by a marker.
  *
  * Contravariant in `In`, so an encoder written for a wider type prints a narrower one. `Out` is invariant: a null cell is not a
  * refinement a format may ignore but a different way of spelling absence, and a format that cannot write one must not be handed
  * an encoder that does - nor the other way about, since a format with a null string wants it used.
  */
trait CsvRowEncoder[-In, Out]:
  def encodeRow(value: In): Out

object CsvRowEncoder:
  /** The encoders this library derives from a product's shape.
    *
    * In their own object rather than in [[CsvRowEncoder]]'s implicit scope, so a format finds an encoder of one's own or none at
    * all: a derived one standing in because the other did not match would write a file that differs from what was asked for.
    * Import these, or pass one, to ask for them.
    */
  object Derived:
    /** For a format with no null string: every cell is a string. */
    inline given plain: [In] => (mir: scala.deriving.Mirror.ProductOf[In]) => CsvRowEncoder[In, IArray[String]] =
      internal.DerivedRowEncoder[In, String, IArray[String]](cellAdmitsNull = false)

    /** For a format that defines a null string: a cell may be absent. */
    inline given withNull: [In] => (mir: scala.deriving.Mirror.ProductOf[In]) => CsvRowEncoder[In, IArray[String | NullT]] =
      internal.DerivedRowEncoder[In, String | NullT, IArray[String | NullT]](cellAdmitsNull = true)
