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

  /** Thunks computing the default values of the fields of the case class `T`, keyed by the field's index. */
  inline def defaultValues[T]: Map[Int, () => Any] = ${ defaultValuesImpl[T] }

  def defaultValuesImpl[T: Type](using Quotes): Expr[Map[Int, () => Any]] =
    import quotes.reflect.*
    val tpe = TypeRepr.of[T]
    val cls = tpe.typeSymbol
    val companion = cls.companionModule
    if !cls.isClassDef || companion.isNoSymbol then '{ Map.empty }
    else
      val fields = cls.primaryConstructor.paramSymss.find(_.headOption.exists(_.isTerm)).getOrElse(Nil)
      val defaults = fields.zipWithIndex.flatMap: (field, i) =>
        if !field.flags.is(Flags.HasDefault) then None
        else
          companion
            .methodMember(s"$$lessinit$$greater$$default$$${i + 1}")
            .headOption
            .map: getter =>
              val select = Ref(companion).select(getter)
              val value = (if tpe.typeArgs.isEmpty then select else select.appliedToTypes(tpe.typeArgs)).asExprOf[Any]
              '{ ${ Expr(i) } -> (() => $value) }
      '{ Map(${ Varargs(defaults) }*) }
    end if
  end defaultValuesImpl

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
