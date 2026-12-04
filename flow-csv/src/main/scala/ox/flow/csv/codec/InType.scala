package ox.flow.csv.codec

import ox.flow.csv.Comment

/** What a format hands a row decoder, spelled as a type.
  *
  * A dialect's settings decide what can appear in a record: whether a cell may be the null string, whether a row may be narrower
  * than the target, whether comments reach the rows. Each is a type here rather than a marker in the settings, so a decoder's
  * parameter says which of them it was written for and the compiler checks it against what the format produces - which is what a
  * marker declared without verifying.
  *
  * Three independent axes, combined by nesting rather than by one type per combination:
  *
  *   - '''cell''': `String`, or `String | NullT` where the format defines a null string
  *   - '''width''': [[Row]] for a record as wide as the target, [[RaggedArray]] where it may be short
  *   - '''comments''': the row alone, or [[Commented]] where a comment marker is defined
  *
  * Contravariance does the checking in one direction only, and that is the useful one: a decoder written for more than a format
  * produces is accepted where the extra cannot arrive, and one written for less is refused where it can. A decoder that reads
  * `String | NullT` reads a format with no null string; one that reads only `String` is refused a format that has one.
  */
object InType:

  /** A record as wide as the target's fields.
    *
    * `IArray` rather than `Array`: a decoder is handed the row and must not be able to change what the next one sees, and the
    * format builds a fresh one per record anyway.
    */
  type Row[+Cell] = IArray[Cell]

  /** A record that may be narrower than the target's fields - see [[RaggedArray]]. */
  type RaggedRow[+Cell] = RaggedArray[Cell]

  /** A record that carries the comment lines which preceded it.
    *
    * Comments are attached rather than interleaved, which is how the backend yields them: a comment is not a record of its own
    * but is collected and handed over with the record that follows. Attaching keeps the ordering, which a `Comment | Row` union
    * loses - two arms of a union have no position between them - and keeps one element type, so nothing downstream matches on a
    * case that is not an element.
    */
  final case class WithComments[+R](comments: Seq[Comment], row: R)

  /** A record of a format that may annotate it, which is the bare record where it did not.
    *
    * A union with the record itself rather than a wrapper alone, so that `R <: Commented[R]`: a decoder ready for the comments
    * is accepted by a format that produces none, while one written for the bare record is refused where comments can arrive.
    * A wrapper on its own has no such relation, and would make the two formats' decoders unrelated types.
    */
  type Commented[+R] = WithComments[R] | R

  /** The cell of a format with no null string: every cell is a string. */
  type PlainCell = String

  /** The cell of a format that defines one: a cell may be the null it matched. */
  type NullableCell = String | NullT

  /* The eight combinations, named for what a dialect produces. Aliases rather than types of their own, so a decoder written
   * against the pieces fits one without naming it, and so the three axes stay visibly independent.
   */

  /** Square rows, plain cells: RFC 4180 with no null string and no comment marker. */
  type Plain = Row[PlainCell]

  /** Square rows, a cell may be null: MySQL, Oracle, PostgreSQL. */
  type Nullable = Row[NullableCell]

  /** Short rows allowed, plain cells. */
  type Short = RaggedRow[PlainCell]

  /** Short rows allowed, a cell may be null. */
  type ShortNullable = RaggedRow[NullableCell]

  /** Square rows, plain cells, comments reach the rows. */
  type CommentedPlain = Commented[Row[PlainCell]]

  /** Square rows, a cell may be null, comments reach the rows. */
  type CommentedNullable = Commented[Row[NullableCell]]

  /** Short rows, plain cells, comments reach the rows. */
  type CommentedShort = Commented[RaggedRow[PlainCell]]

  /** Short rows, a cell may be null, comments reach the rows. */
  type CommentedShortNullable = Commented[RaggedRow[NullableCell]]

  /** What a header record is, before anything has been read from it.
    *
    * The same two axes as a row but for the one record: a header's cells are the column names, which cannot be the null string
    * in a format that defines one - a null column name is not a name - so only the comment axis varies. A header is never short:
    * its width is what defines the record's width.
    */
  type HeaderRow = Row[PlainCell]

  /** A header with the comments that preceded it, for a format that defines a comment marker.
    *
    * Comments can precede the header as well as the rows, so the first record's comments belong to it the same way.
    */
  type CommentedHeaderRow = Commented[Row[PlainCell]]
end InType
