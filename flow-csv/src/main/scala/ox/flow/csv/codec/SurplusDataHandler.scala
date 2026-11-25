package ox.flow.csv.codec

/** Decides what becomes of the cells a row has beyond [[T]]'s fields.
  *
  * Unlike [[MissingDataFallback]] and [[NullFallback]], which answer for one field, this answers for the row: the surplus cells are real
  * data, so the instance is handed the value decoded from the fields that did fit, along with the cells that did not, and returns the
  * value to emit. That covers dropping them, folding them into a field, collecting them into one of [[T]]'s own, or refusing the row by
  * throwing.
  *
  * The default drops them. It is in the companion, so it applies with no import; shadow it where the surplus matters:
  *
  * {{{
  * given SurplusDataHandler[Row] = (row, surplus) => row.copy(extras = surplus.toSeq.map(Option(_).getOrElse("")))
  * }}}
  *
  * Always consulted for a row wider than [[T]], whatever the format: a wider row is data the target type has no room for, and what to do
  * about it is a property of the type rather than of the dialect.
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
  /** @param decoded
    *   the value built from the cells that matched [[T]]'s fields
    * @param surplus
    *   the cells beyond them, in the order they appeared, `null` where the format's null string matched
    */
  def withSurplus(decoded: T, surplus: IArray[String | Null]): T
end SurplusDataHandler

object SurplusDataHandler:

  /** Drops the surplus cells. Applies unless a more specific instance is in scope. */
  given [T]: SurplusDataHandler[T] = (decoded, _) => decoded
end SurplusDataHandler
