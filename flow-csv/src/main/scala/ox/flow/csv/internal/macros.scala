package ox.flow.csv.internal

import ox.flow.csv.codec.Encoder

import scala.annotation.publicInBinary
import scala.compiletime.constValueTuple
import scala.deriving.Mirror
import scala.quoted.*

@publicInBinary
private[csv] object macros:
  inline def fieldLabels[T](using m: Mirror.ProductOf[T]): IArray[String] =
    IArray.from(constValueTuple[m.MirroredElemLabels].toList.asInstanceOf[List[String]])

  /** Summons an `Encoder[T, Cell]`, explaining why there's none for an `Option` when writing a format without a null string. */
  inline def summonEncoder[T, Cell]: Encoder[T, Cell] = ${ summonEncoderImpl[T, Cell] }

  def summonEncoderImpl[T: Type, Cell: Type](using Quotes): Expr[Encoder[T, Cell]] =
    import quotes.reflect.*
    Implicits.search(TypeRepr.of[Encoder[T, Cell]]) match
      case s: ImplicitSearchSuccess => s.tree.asExprOf[Encoder[T, Cell]]
      case f                        =>
        val note =
          if TypeRepr.of[T] <:< TypeRepr.of[Option[Any]] then
            "\n\nThe format defines no null string, so an absent value can't be written. Use a format with a null string."
          else ""
        report.errorAndAbort(f.asInstanceOf[ImplicitSearchFailure].explanation + note)
    end match
  end summonEncoderImpl
end macros
