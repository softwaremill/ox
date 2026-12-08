package ox.flow.csv.codec

import ox.flow.csv.Comment

/** One parsed record, as the dialect's own cells.
  *
  * `Cell` is what one cell may hold, and is the axis a dialect moves: [[PlainCell]] where it defines no null string,
  * [[NullableCell]] where it does. Covariant, as a container of what was read is: a record of `String` is a record of
  * `String | NullT` to anything willing to meet a null it will not find.
  *
  * The remaining axes nest around this one rather than multiplying cases of it:
  *   - '''width''': [[RaggedArray]] where the dialect allows a record narrower than the target
  *   - '''comments''': [[Commented]] where a comment marker is defined
  *
  * Contravariance checks the cell axis in one direction, and that is the useful one: a decoder reading `String | NullT` reads a
  * dialect with no null string, and one reading only `String` is refused a dialect that has one.
  */
type Row[+Cell] = IArray[Cell]

object Row:

  /* ----------------------------------------------------------------- cells */

  /** A cell of a dialect that defines no null string: it holds text and nothing else. */
  type PlainCell = String

  /** A cell of a dialect that defines a null string, which such a cell may have matched. */
  type NullableCell = String | NullT

  /* --------------------------------------------------------------- records */

  /** Records of any width, plain cells: the unrestricted case. */
  type Plain = Row[PlainCell]

  /** Records of any width, a cell may be null. */
  type Nullable = Row[NullableCell]

  /** The record a comment preceded, where the dialect defines a comment marker.
    *
    * A comment is not a cell and is not a record: the backend writes it with a call of its own, so it is kept beside the record
    * rather than inside it.
    */
  final case class WithComments[+R](comments: Seq[Comment], row: R)

  /** A record that may carry the comments that preceded it.
    *
    * A union rather than a wrapper, so a record with no comment before it stays the record: a dialect that reads comments
    * accepts one that never produced any, which a required wrapper would not.
    */
  type Commented[+R] = WithComments[R] | R

end Row
