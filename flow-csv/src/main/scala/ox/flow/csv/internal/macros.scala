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

  /** Thunks computing the default values of the fields of the case class `T`, keyed by the field's index.
    *
    * A default value is skipped if its type doesn't conform to the field's type, e.g. `value: A = "text"` in `Box[Int]`. If the companion
    * object holding the default values can't be referenced from the call site (e.g. the class is local to a method), they are all skipped,
    * with a warning.
    */
  inline def defaultValues[T]: Map[Int, () => Any] = ${ defaultValuesImpl[T] }

  def defaultValuesImpl[T: Type](using Quotes): Expr[Map[Int, () => Any]] =
    import quotes.reflect.*
    val tpe = TypeRepr.of[T].dealias
    tpe.classSymbol match
      case None      => '{ Map.empty }
      case Some(cls) =>
        val companion = cls.companionModule
        val params = cls.primaryConstructor.paramSymss.find(_.headOption.exists(_.isTerm)).getOrElse(Nil)
        if companion.isNoSymbol || !params.exists(_.flags.is(Flags.HasDefault)) then '{ Map.empty }
        else
          companionRef(tpe, companion) match
            case None =>
              report.warning(
                s"The default values of the fields of ${cls.name} are not used when decoding, as its companion object can't be referenced " +
                  s"here. Define ${cls.name} in a package, or in an object."
              )
              '{ Map.empty }
            case Some(ref) =>
              val defaults = params.zipWithIndex.flatMap: (param, i) =>
                if !param.flags.is(Flags.HasDefault) then None
                else
                  companion
                    .methodMember(s"$$lessinit$$greater$$default$$${i + 1}")
                    .headOption
                    .flatMap: getter =>
                      val select = ref.select(getter)
                      val isPolymorphic = getter.paramSymss.headOption.exists(_.headOption.exists(_.isType))
                      val value = if isPolymorphic then select.appliedToTypes(tpe.typeArgs) else select
                      val fieldType = tpe.memberType(cls.caseFields(i))
                      if value.tpe.widen <:< fieldType then Some('{ ${ Expr(i) } -> (() => ${ value.asExprOf[Any] }) }) else None
              '{ Map(${ Varargs(defaults) }*) }
          end match
        end if
    end match
  end defaultValuesImpl

  /** A reference to the companion object of `tpe`'s class, which is valid at the call site. */
  private def companionRef(using Quotes)(tpe: quotes.reflect.TypeRepr, companion: quotes.reflect.Symbol): Option[quotes.reflect.Term] =
    import quotes.reflect.*
    def isStatic(owner: Symbol): Boolean = owner.isPackageDef || (owner.flags.is(Flags.Module) && isStatic(owner.owner))
    def enclosingClasses: Iterator[Symbol] = Iterator.iterate(Symbol.spliceOwner)(_.owner).takeWhile(!_.isNoSymbol).filter(_.isClassDef)
    if isStatic(companion.owner) then Some(Ref(companion))
    else
      val typeConstructor = tpe match
        case AppliedType(tycon, _) => tycon
        case other                 => other
      typeConstructor match
        // e.g. `origin.Nested`, where `origin` is a value
        case TypeRef(prefix: TermRef, _) => Some(Ref.term(prefix).select(companion))
        // e.g. `Nested`, referenced within the class which defines it
        case TypeRef(ThisType(owner), _) if enclosingClasses.contains(owner.typeSymbol) => Some(This(owner.typeSymbol).select(companion))
        case _                                                                          => None
    end if
  end companionRef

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
