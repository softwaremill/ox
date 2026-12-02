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

  private def headerRecordType(using Quotes): quotes.reflect.TypeRepr =
    import quotes.reflect.*
    TypeRepr.of[ox.flow.csv.Header]

  /** `HeaderMode[T, Out]` for one of the three shapes: `Header`, `T`, or their union. */
  private def headerModeType[T: Type](using Quotes)(out: quotes.reflect.TypeRepr): quotes.reflect.TypeRepr =
    import quotes.reflect.*
    TypeRepr.of[ox.flow.csv.format.HeaderMode].appliedTo(List(TypeRepr.of[T], out))

  transparent inline def headerModeIsForcedHeader[S, T]: Boolean = ${ headerModeIsForcedHeaderImpl[S, T] }

  /** Whether `S`'s header mode always yields a header - the forced-header shape. */
  def headerModeIsForcedHeaderImpl[S: Type, T: Type](using Quotes): Expr[Boolean] =
    Expr(headerModeTypeOf[S, T] <:< headerModeType[T](headerRecordType))

  transparent inline def headerModeIsForcedData[S, T]: Boolean = ${ headerModeIsForcedDataImpl[S, T] }

  /** Whether `S`'s header mode always yields a row - the no-header shape. */
  def headerModeIsForcedDataImpl[S: Type, T: Type](using Quotes): Expr[Boolean] =
    import quotes.reflect.*
    Expr(headerModeTypeOf[S, T] <:< headerModeType[T](TypeRepr.of[T]))

  transparent inline def headerModeIsOptionalHeader[S, T]: Boolean = ${ headerModeIsOptionalHeaderImpl[S, T] }

  /** Whether `S`'s header mode yields either - the optional-header shape. */
  def headerModeIsOptionalHeaderImpl[S: Type, T: Type](using Quotes): Expr[Boolean] =
    import quotes.reflect.*
    Expr(headerModeTypeOf[S, T] <:< headerModeType[T](OrType(headerRecordType, TypeRepr.of[T])))

  /** Summons the header mode `S` names, as a `HeaderMode[T, Out]`.
    *
    * The instance is searched for at `H[T]`, the type `S` actually carries, so a mode of one's own is the one that runs; it is handed back
    * widened to `HeaderMode[T, Out]`, which is all the format needs. `Out` is passed in rather than read off `H[T]` so that the call site
    * states the shape it is building, and a mismatch is a type error here instead of a wrong shape later.
    */
  transparent inline def summonHeaderMode[S, T, Out <: T | ox.flow.csv.Header]
      : ox.flow.csv.format.HeaderMode[T, Out] =
    ${ summonHeaderModeImpl[S, T, Out] }

  def summonHeaderModeImpl[S: Type, T: Type, Out <: T | ox.flow.csv.Header: Type](using
      Quotes
  ): Expr[ox.flow.csv.format.HeaderMode[T, Out]] =
    import quotes.reflect.*
    val modeType = headerModeTypeOf[S, T]
    Implicits.search(modeType) match
      case s: ImplicitSearchSuccess =>
        s.tree.asExprOf[ox.flow.csv.format.HeaderMode[T, Out]]
      case f: ImplicitSearchFailure =>
        report.errorAndAbort(
          s"No given instance of the header mode ${modeType.show} the settings name.\n\n" + f.explanation
        )
    end match
  end summonHeaderModeImpl

  /** `H[T]` for the one `HeaderModeSetting[H]` among `S`'s parts.
    *
    * Exactly one, or it is an error: every format reads a first record somehow, so a mode is always set - the seeds all carry one - and two
    * would be a contradiction, since `ForceHeaderSized` and `ForceData` cannot both hold. The builder is what keeps `S` to a single mode, by
    * replacing rather than accumulating.
    */
  private def headerModeTypeOf[S: Type, T: Type](using Quotes): quotes.reflect.TypeRepr =
    import quotes.reflect.*

    def intersectionToList(repr: TypeRepr): List[TypeRepr] = repr.dealias match
      case AndType(l, r) => intersectionToList(l) ++ intersectionToList(r)
      case other         => List(other)

    intersectionToList(TypeRepr.of[S])
      .collect:
        case AppliedType(tycon, List(h)) if tycon =:= TypeRepr.of[ox.flow.csv.format.HeaderModeSetting] =>
          h.appliedTo(TypeRepr.of[T])
      match
        case mode :: Nil => mode
        case Nil         =>
          report.errorAndAbort(
            s"The settings carry no header mode. Set one with `.withHeaderMode`, or start from a seed in `Format.Builder`."
          )
        case several =>
          report.errorAndAbort(
            s"The settings carry more than one header mode: ${several.map(_.show).mkString(", ")}. A format has exactly one."
          )
  end headerModeTypeOf

  /** The [[ox.flow.csv.codec.SurplusDataHandler]] the settings name, as [[summonHeaderMode]] does for the header mode. */
  transparent inline def summonSurplusMode[S, T]: ox.flow.csv.codec.SurplusDataHandler[T] =
    ${ summonSurplusModeImpl[S, T] }

  def summonSurplusModeImpl[S: Type, T: Type](using Quotes): Expr[ox.flow.csv.codec.SurplusDataHandler[T]] =
    import quotes.reflect.*
    val modeType = surplusModeTypeOf[S, T]
    Implicits.search(modeType) match
      case s: ImplicitSearchSuccess =>
        s.tree.asExprOf[ox.flow.csv.codec.SurplusDataHandler[T]]
      case f: ImplicitSearchFailure =>
        report.errorAndAbort(
          s"No given instance of the surplus mode ${modeType.show} the settings name, so what becomes of a row wider than the " +
            s"target's fields is undecided.\n\nPut one of the three in scope, or write your own:\n" +
            s"  given SurplusDataHandler[${TypeRepr.of[T].show}] = summon[SurplusDataHandler.Ignore[${TypeRepr.of[T].show}]]      // drop the surplus, whatever it holds\n" +
            s"  given SurplusDataHandler[${TypeRepr.of[T].show}] = summon[SurplusDataHandler.Throw[${TypeRepr.of[T].show}]]       // refuse any row that has one\n" +
            s"  given SurplusDataHandler[${TypeRepr.of[T].show}] = summon[SurplusDataHandler.IgnoreEmpty[${TypeRepr.of[T].show}]] // drop it only where every cell is empty\n" +
            s"  given SurplusDataHandler[${TypeRepr.of[T].show}] = (decoded, surplus, fieldNames) => ???        // decide for yourself\n\n" +
            f.explanation
        )
    end match
  end summonSurplusModeImpl

  /** `M[T]` for the one `SurplusModeSetting[M]` among `S`'s parts, as [[headerModeTypeOf]] does for the header mode. */
  private def surplusModeTypeOf[S: Type, T: Type](using Quotes): quotes.reflect.TypeRepr =
    import quotes.reflect.*

    def intersectionToList(repr: TypeRepr): List[TypeRepr] = repr.dealias match
      case AndType(l, r) => intersectionToList(l) ++ intersectionToList(r)
      case other         => List(other)

    intersectionToList(TypeRepr.of[S])
      .collect:
        case AppliedType(tycon, List(m)) if tycon =:= TypeRepr.of[ox.flow.csv.format.SurplusModeSetting] =>
          m.appliedTo(TypeRepr.of[T])
      match
        case mode :: Nil => mode
        case Nil         =>
          report.errorAndAbort(
            "The settings carry no surplus mode. Set one with `.withSurplusMode`, or start from a seed in `Format.Builder`."
          )
        case several =>
          report.errorAndAbort(
            s"The settings carry more than one surplus mode: ${several.map(_.show).mkString(", ")}. A format has exactly one."
          )
  end surplusModeTypeOf

  /** `S` with its surplus mode replaced by `SurplusModeSetting[M]`.
    *
    * A replacing setting rather than an additive one: every seed already names a mode, so intersecting a second would leave `S`
    * carrying two and `build` would refuse it. The parts are therefore taken apart, the one that names a mode dropped, and the new
    * one put in its place - so the last call wins, as setting a dialect's property twice should.
    */
  transparent inline def withSurplusModeOf[S, M[t] <: ox.flow.csv.codec.SurplusDataHandler[t]](
      settings: ox.flow.csv.format.Format.Builder.Settings
  ): Any = ${ withSurplusModeOfImpl[S, M]('settings) }

  def withSurplusModeOfImpl[S: Type, M[t] <: ox.flow.csv.codec.SurplusDataHandler[t]: Type](
      settings: Expr[ox.flow.csv.format.Format.Builder.Settings]
  )(using Quotes): Expr[Any] =
    import quotes.reflect.*
    replacingSetting[S](TypeRepr.of[ox.flow.csv.format.SurplusModeSetting], TypeRepr.of[M], "surplus mode", settings)

  /** As [[withSurplusModeOf]], for the header mode. */
  transparent inline def withHeaderModeOf[S, H[t] <: ox.flow.csv.format.HeaderMode[t, ?]](
      settings: ox.flow.csv.format.Format.Builder.Settings
  ): Any = ${ withHeaderModeOfImpl[S, H]('settings) }

  def withHeaderModeOfImpl[S: Type, H[t] <: ox.flow.csv.format.HeaderMode[t, ?]: Type](
      settings: Expr[ox.flow.csv.format.Format.Builder.Settings]
  )(using Quotes): Expr[Any] =
    import quotes.reflect.*
    replacingSetting[S](TypeRepr.of[ox.flow.csv.format.HeaderModeSetting], TypeRepr.of[H], "header mode", settings)

  /** A [[ox.flow.csv.format.Format.Builder]] over `S` with its one `Setting[?]` part replaced by `Setting[M]`.
    *
    * Both the header mode and the surplus mode are replacing settings rather than additive ones: every seed already names one, so
    * intersecting a second would leave `S` carrying two and `build` would refuse it. The parts are therefore taken apart, the one
    * that names a mode dropped, and the new one put in its place - so the last call wins, as setting a dialect's property twice
    * should.
    */
  private def replacingSetting[S: Type](using Quotes)(
      setting: quotes.reflect.TypeRepr,
      mode: quotes.reflect.TypeRepr,
      name: String,
      settings: Expr[ox.flow.csv.format.Format.Builder.Settings]
  ): Expr[Any] =
    import quotes.reflect.*

    def intersectionToList(repr: TypeRepr): List[TypeRepr] = repr.dealias match
      case AndType(l, r) => intersectionToList(l) ++ intersectionToList(r)
      case other         => List(other)

    val parts = intersectionToList(TypeRepr.of[S])

    // an abstract `S` - a type parameter of some enclosing helper - carries no parts the macro can read, so the intersection
    // cannot be computed and the result would degrade to `Any`, surfacing far away as `value build is not a member of Any`
    parts.find(_.typeSymbol.isAbstractType).foreach: abstractPart =>
      report.errorAndAbort(
        s"Type must be fully known to apply setting: $name, but ${abstractPart.show} is abstract"
      )

    // `Any` is the identity of `&`, so `Builder[Any]` is the empty seed: it names no setting, and the one below is simply added
    val keep = parts.filterNot: part =>
      part =:= TypeRepr.of[Any] || (part match
        case AppliedType(tycon, List(_)) => tycon =:= setting
        case _                           => false)

    val rebuilt = keep.foldRight(setting.appliedTo(mode))((part, acc) => AndType(part, acc))

    rebuilt.asType match
      case '[t] => '{ ox.flow.csv.format.Format.Builder.unsafeFromSettings[t]($settings) }
  end replacingSetting

  /** Summons a `CsvEncoder[H]`, reporting a failed search for an `Option` field with a note appended.
    *
    * A format with no null string encodes every field through a plain `CsvEncoder`, which has no `Option` instance - the usual reason this
    * fails. Rather than replace the compiler's message, the search failure's own `explanation` is re-emitted with the note under it, so the
    * error still names the exact type it could not find. Only an `Option` field gets the note; anything else is reported unchanged.
    */
  inline def summonEncoderOrExplain[H]: ox.flow.csv.codec.CsvEncoder[H] = ${ summonEncoderOrExplainImpl[H] }

  def summonEncoderOrExplainImpl[H: Type](using Quotes): Expr[ox.flow.csv.codec.CsvEncoder[H]] =
    import quotes.reflect.*
    val encoderType = TypeRepr.of[ox.flow.csv.codec.CsvEncoder[H]]

    Implicits.search(encoderType) match
      case s: ImplicitSearchSuccess => s.tree.asExprOf[ox.flow.csv.codec.CsvEncoder[H]]
      case f: ImplicitSearchFailure =>
        val note =
          if TypeRepr.of[H] <:< TypeRepr.of[Option[Any]] then //explicit note to guide user to proper usage of API
            "\n\nNote: If you wish to write null, define the format with a nullString and provide a CsvEncoderWithNull."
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
