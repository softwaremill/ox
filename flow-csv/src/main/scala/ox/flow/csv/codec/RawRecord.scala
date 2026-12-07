package ox.flow.csv.codec

import ox.flow.csv.Comment

/** What a format hands a row decoder, spelled as a type.
  *
  * A dialect's settings decide what can appear in a record: whether a cell may be the null string, whether a row may be narrower
  * than the target, whether comments reach the rows, whether the first record may be the column names. Each is a type here
  * rather than a marker in the settings, so a decoder's parameter says which of them it was written for and the compiler checks
  * it against what the format produces - which is what a marker declared without verifying.
  *
  * Four independent axes, combined by nesting rather than by one type per combination:
  *
  *   - '''cell''': `String`, or `String | NullT` where the format defines a null string
  *   - '''width''': [[Row]] for a record that may be any width, [[SquareRow]] where the dialect forbids a short one
  *   - '''comments''': the record alone, or [[Commented]] where a comment marker is defined
  *   - '''header''': the record alone, or [[HeaderOrData]] where the first one may be the names instead
  *
  * Contravariance does the checking in one direction only, and that is the useful one: a decoder written for more than a format
  * produces is accepted where the extra cannot arrive, and one written for less is refused where it can. A decoder that reads
  * `String | NullT` reads a format with no null string; one that reads only `String` is refused a format that has one.
  */
object RawRecord:

  /* ----------------------------------------------------------------- cells */

  type PlainCell = String

  type NullableCell = String | NullT

  type Row[+Cell] = IArray[Cell]
  
  final case class WithComments[+R](comments: Seq[Comment], row: R)

  type Commented[+R] = WithComments[R] | R

  /** Records of any width, plain cells: the unrestricted case. */
  type Plain = Row[PlainCell]

  /** Records of any width, a cell may be null. */
  type Nullable = Row[NullableCell]

end RawRecord
