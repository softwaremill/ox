package ox.flow.csv.codec

import ox.flow.csv.CsvException

/** Decides what becomes of the cells a row has beyond [[T]]'s fields.
  *
  *
  * There is no default: which of the three answers runs is named by the format's settings, as [[ox.flow.csv.format.HeaderMode]] is
  * for the first record, and a format whose settings name the bare trait leaves the choice to whoever builds it:
  *
  * {{{
  * given SurplusDataHandler[Row] = summon[SurplusDataHandler.IgnoreEmpty[Row]]
  * given SurplusDataHandler[Row] = (row, surplus, _) => row.copy(extras = surplus.toSeq.map(Option(_).getOrElse("")))
  * }}}
  *
  * Consulted only for a row wider than [[T]]: a wider row is data the target type has no room for, and what to do about it is a
  * property of the dialect - a writer that pads to the sheet's width leaves trailing empties, and one that does not never will.
  *
  * @todo
  *   A [[T]] whose last field is a repeated parameter has no surplus to speak of - the vararg absorbs every cell past the fixed fields,
  *   each decoded through the [[CsvDecoder]] for its element type - so no instance of this is summoned for such a type. The two are
  *   exclusive by construction rather than by setting. Not implemented: `Mirror.ProductOf` reports `rest: String*` and `rest: Seq[String]`
  *   alike, so spotting the repeated flag needs a macro over the constructor, and `size` then stops being the row's width and becomes the
  *   count of fixed fields.
  *
  * @see
  *   [[MissingDataFallback]] for the opposite case, a row with too few cells
  */
trait SurplusDataHandler[T]:
  /** Called only for a row that genuinely overflows, so `surplus` is never empty: a row of exactly [[T]]'s width has no surplus to
    * answer for and is emitted without consulting this at all. [[Throw]] rests on that - it refuses every row it is handed.
    *
    * @param decoded
    *   the value built from the cells that matched [[T]]'s fields
    * @param surplus
    *   the cells beyond them, in the order they appeared, at least one, `null` where the format's null string matched
    * @param fieldNames
    *   [[T]]'s field names, in declaration order, as [[ox.flow.csv.format.HeaderMode.decode]] is given them. Its size is the width
    *   the row was expected to have, which an error reports and which [[surplus]] is counted from
    */
  def withSurplus(decoded: T, surplus: IArray[String | Null], fieldNames: Seq[String]): T
end SurplusDataHandler

object SurplusDataHandler:

  /** Drops the surplus cells, whatever they hold.
    *
    * Its own type, not just an instance, so a format that means to drop the surplus can ask for exactly this and no other - as
    * [[ox.flow.csv.format.HeaderMode]]'s three cases do for the first record.
    */
  final class Ignore[T] private () extends SurplusDataHandler[T]:
    def withSurplus(decoded: T, surplus: IArray[String | Null], fieldNames: Seq[String]): T = decoded

  object Ignore:
    given instance:[T] => Ignore[T] = Ignore[T]()

  /** Refuses any row wider than [[T]]'s fields.
    *
    * @throws ox.flow.csv.CsvException.ParserException.DecodingException.RowDecodeException.SurplusDecodeException.TooManyColumns
    *   for every row that has a surplus cell at all
    */
  final class Throw[T] private () extends SurplusDataHandler[T]:
    def withSurplus(decoded: T, surplus: IArray[String | Null], fieldNames: Seq[String]): T =
      throw CsvException.ParserException.DecodingException.RowDecodeException.SurplusDecodeException.TooManyColumns(fieldNames.size, fieldNames.size + surplus.length)

  object Throw:
    given instance:[T] => Throw[T] = Throw[T]()

  /** Drops the surplus only where every one of its cells is empty, and refuses the row otherwise.
    *
    * For a writer that pads a row out to the sheet's width rather than to the record's: Excel puts a delimiter after the last value
    * a row has, once for every column the sheet holds, so a row of three values in a five-column sheet arrives with two trailing
    * empties. Those carry nothing and can go, while a surplus with anything in it is data the target type has no room for and
    * should not be dropped silently.
    *
    * A `null` cell - which only a format with a null string can produce - counts as empty here: both mean the writer had no value.
    *
    * @throws ox.flow.csv.CsvException.ParserException.DecodingException.RowDecodeException.SurplusDecodeException.TooManyColumns
    *   if any surplus cell holds a value
    */
  final class IgnoreEmpty[T] private () extends SurplusDataHandler[T]:
    def withSurplus(decoded: T, surplus: IArray[String | Null], fieldNames: Seq[String]): T =
      if surplus.forall(cell => cell == null || cell.nn.isEmpty) then decoded
      else throw CsvException.ParserException.DecodingException.RowDecodeException.SurplusDecodeException.TooManyColumns(fieldNames.size, fieldNames.size + surplus.length)

  object IgnoreEmpty:
    given instance:[T] => IgnoreEmpty[T] = IgnoreEmpty[T]()

end SurplusDataHandler
