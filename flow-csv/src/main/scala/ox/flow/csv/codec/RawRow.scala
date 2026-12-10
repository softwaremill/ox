package ox.flow.csv.codec

import ox.flow.csv.Comment

import scala.annotation.publicInBinary
import scala.reflect.ClassTag

/** One record, as the backend handed it over and before anything is decoded.
  *
  * `Cell` is what one cell may hold, and is the axis a dialect moves: [[RawRow.PlainCell]] where it defines no null string,
  * [[RawRow.NullableCell]] where it does. Covariant, as a container of what was read is: a record of `String` is a record of
  * `String | NullT` to anything willing to meet a null it will not find.
  *
  * Two cases, because a record of no cells is not a short record but a different thing:
  *   - [[RawRow.NonEmpty]] is a record of at least one cell, which is every record a parse produces - a blank line arrives as
  *     one empty cell, never as none
  *   - [[RawRow.Empty]] is no cells at all, which a parse never produces and a printer writes as a blank line
  *
  * The asymmetry is the point: the case that cannot be read can still be written, so the type says which side may meet it
  * rather than leaving every decoder to handle a record that cannot arrive.
  */
sealed trait RawRow[+Cell] extends Equals:
  /** How many cells the record carries, which is not the target's field count. */
  def size: Int

  /** The cells, in the order the record carries them. */
  def cells: IArray[Cell]

  /** The cell at `i`, or nothing where the record carries none there.
    *
    * An `Option` rather than an exception: a record shorter than the target is a thing a dialect may legitimately produce,
    * so asking past its end is a question with an answer rather than a mistake.
    */
  def at(i: Int): Option[Cell] = if i >= 0 && i < size then Some(cells(i)) else None

  /** The cells past `n`, which may be none of them. */
  def drop(n: Int): RawRow[Cell]

object RawRow:


  /** A record of at least one cell.
    *
    * Every record a parse yields: a blank line arrives as one empty cell, so a record of no cells is something only a
    * printer meets. The constructor is private so that the arity cannot be worked around - [[of]] takes a first cell
    * apart from the rest, so non-emptiness is the signature rather than a check.
    */
  final case class NonEmpty[+Cell] private (cells: IArray[Cell]) extends RawRow[Cell]:
    def size: Int = cells.length

    def drop(n: Int): RawRow[Cell] =
      val rest = cells.drop(n)
      if rest.isEmpty then Empty else new NonEmpty(rest)

    /** The first cell, which a record of this type always has. */
    def head: Cell = cells(0)

    /** Reads this record as `T`, by whatever decoder reads records of these cells. */
    def as[T, C >: Cell](using decoder: RowDecoder[RawRow[C], T]): T = decoder.decodeRow(this)

    /** Equal to another record carrying the same cells.
      *
      * Written rather than generated: the cells are an `IArray`, which is a Java array underneath, so the equality a case
      * class derives would compare the arrays by reference and call two records of the same cells different.
      *
      * `canEqual` is asked of the other side as well, so the comparison is symmetric even where that side is a subtype
      * that would refuse it. The cases are disjoint, so a record of cells is never equal to a record of none.
      */
    override def equals(other: Any): Boolean = other match
      case that: NonEmpty[?] =>
        (this eq that) || (that.canEqual(this) &&
          java.util.Arrays.equals(cells.asInstanceOf[Array[AnyRef]], that.cells.asInstanceOf[Array[AnyRef]]))
      case _ => false

    /** Whether `other` is the kind of record this may be compared with - [[scala.Equals]]'s half of the contract. */
    override def canEqual(other: Any): Boolean = other.isInstanceOf[NonEmpty[?]]

    override def hashCode: Int = java.util.Arrays.hashCode(cells.asInstanceOf[Array[AnyRef]])

    override def toString: String = cells.mkString("RawRow(", ", ", ")")
  end NonEmpty

  object NonEmpty:
    /** The record of these cells, at least one of which is given apart from the rest.
      *
      * Non-emptiness comes from the signature rather than from a check, so there is nothing to fail and nothing to unwrap.
      */
    def of[Cell: ClassTag](first: Cell, rest: Cell*): NonEmpty[Cell] =
      new NonEmpty(IArray.from(first +: rest))

    /** The record of these cells, where the caller already knows there is at least one.
      *
      * The parse boundary: the backend never yields a record of no cells, so the check this skips is one that could not
      * fail. Not for general use - [[of]] is the constructor whose signature carries the invariant.
      */
    @publicInBinary 
    private [csv] def unsafe[Cell](cells: IArray[Cell]): NonEmpty[Cell] = new NonEmpty(cells)
  end NonEmpty

  /** A record of no cells.
    *
    * Nothing a parse yields: the backend reads a blank line as a record of one empty cell, indistinguishable from a line
    * holding `""`, so a record of no cells never arrives. It is what a printer is handed to write a blank line, and a
    * decoder written for [[NonEmpty]] is refused it - which is the asymmetry stated in the type rather than left to each
    * decoder to handle a case that cannot reach it.
    */
  case object Empty extends RawRow[Nothing]:
    def size: Int = 0
    override def canEqual(other: Any): Boolean = other.isInstanceOf[Empty.type]
    def cells: IArray[Nothing] = IArray.empty[Nothing](using ClassTag.Nothing)
    def drop(n: Int): RawRow[Nothing] = this

  /* ----------------------------------------------------------------- cells */

  /** A cell of a dialect that defines no null string: it holds text and nothing else. */
  type PlainCell = String

  /** A cell of a dialect that defines a null string, which such a cell may have matched. */
  type NullableCell = String | NullT

  /* --------------------------------------------------------------- records */

  /** Records of any width, plain cells: the unrestricted case. */
  type Plain = RawRow[PlainCell]

  /** Records of any width, a cell may be null. */
  type Nullable = RawRow[NullableCell]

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

end RawRow
