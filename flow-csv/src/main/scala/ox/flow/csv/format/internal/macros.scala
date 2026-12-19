package ox.flow.csv.format.internal

import scala.annotation.publicInBinary
import scala.compiletime.{constValue, erasedValue}
import scala.deriving.Mirror.ProductOf
import scala.quoted.{Expr, Quotes, Type, quotes}

@publicInBinary
private[ox] object macros:

  transparent inline def isSubtypeOf[Sub, Super]: Boolean = ${ isSubtypeOfImpl[Sub, Super] }

  /** Whether `T` is exactly `Nothing`.
    *
    * Distinct from `isSubtypeOf[T, Nothing]` only in intent, but worth its own name: `Nothing` sits below every type, so a type parameter
    * that reduced to it answers every subtype question affirmatively and would be classified by whichever test ran first.
    */
  transparent inline def isNothing[T]: Boolean = ${ isNothingImpl[T] }

  def isNothingImpl[T: Type](using Quotes): Expr[Boolean] =
    import quotes.reflect.TypeRepr
    Expr(TypeRepr.of[T] =:= TypeRepr.of[Nothing])

  def isSubtypeOfImpl[Sub: Type, Super: Type](using Quotes): Expr[Boolean] =
    import quotes.reflect.TypeRepr
    if TypeRepr.of[Sub] <:< TypeRepr.of[Super] then Expr(true) else Expr(false)

  /** Whether `S` says the dialect defines a null string, and so that a cell can arrive as [[ox.flow.csv.codec.NullT]]. */
  transparent inline def hasNullString[S]: Boolean = ${ hasNullStringImpl[S] }

  def hasNullStringImpl[S: Type](using Quotes): Expr[Boolean] =
    import quotes.reflect.*
    Expr(TypeRepr.of[S] <:< TypeRepr.of[ox.flow.csv.format.HasNullString])

  /** Whether `S` says the dialect defines a comment marker, and so that a record can arrive carrying the comments before it. */
  transparent inline def hasCommentMarker[S]: Boolean = ${ hasCommentMarkerImpl[S] }

  def hasCommentMarkerImpl[S: Type](using Quotes): Expr[Boolean] =
    import quotes.reflect.*
    Expr(TypeRepr.of[S] <:< TypeRepr.of[ox.flow.csv.format.HasCommentMarker])

  /** Summons a `CellEncoder[H]`, reporting a failed search for an `Option` field with a note appended.
    *
    * A format with no null string encodes every field through a plain `CellEncoder`, which has no `Option` instance - the usual reason this
    * fails. Rather than replace the compiler's message, the search failure's own `explanation` is re-emitted with the note under it, so the
    * error still names the exact type it could not find. Only an `Option` field gets the note; anything else is reported unchanged.
    */
  inline def summonEncoderOrExplain[H, Cell]: ox.flow.csv.codec.Encoder[H, Cell] = ${ summonEncoderOrExplainImpl[H, Cell] }

  def summonEncoderOrExplainImpl[H: Type, Cell: Type](using Quotes): Expr[ox.flow.csv.codec.Encoder[H, Cell]] =
    import quotes.reflect.*
    val encoderType = TypeRepr.of[ox.flow.csv.codec.Encoder[H, Cell]]

    Implicits.search(encoderType) match
      case s: ImplicitSearchSuccess => s.tree.asExprOf[ox.flow.csv.codec.Encoder[H, Cell]]
      case f: ImplicitSearchFailure @unchecked =>
        val note =
          if TypeRepr.of[H] <:< TypeRepr.of[Option[Any]] then //explicit note to guide user to proper usage of API
            "\n\nNote: this format writes no null cell, so an Option field has no encoder for it. Define the format with a nullString - its encoder is then summoned at String | NullT, where Option is supported."
          else ""
        report.errorAndAbort(f.explanation + note)
    end match
  end summonEncoderOrExplainImpl

  private inline def parseRec[Tup <: Tuple](i: Int, buffer: Array[String]): Array[String] =
    inline erasedValue[Tup] match
      case _: EmptyTuple => buffer
      case _: (h *: t)   =>
        buffer(i) = constValue[h].asInstanceOf[String]
        parseRec[t](i + 1, buffer)

  inline def fieldLabels[T](using mir: ProductOf[T]): Array[String] =
    type MirroredLabels = mir.MirroredElemLabels
    val size = constValue[Tuple.Size[MirroredLabels]]

    parseRec[MirroredLabels](0, new Array[String](size))
end macros
