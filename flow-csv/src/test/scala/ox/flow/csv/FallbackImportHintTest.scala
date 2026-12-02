package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.compiletime.testing.typeCheckErrors

/** A row the hint tests can name from a string - `typeCheckErrors` resolves its argument at the top level. */
case class FallbackHintRow(a: String, b: Int)

/** Every predefined format summons a [[ox.flow.csv.codec.SurplusDataHandler]], and that search fails first, masking the hints these
  * cases are about. The snippets below import this, since a `typeCheckErrors` argument is resolved at the top level and sees no
  * local givens - and it lives in an object rather than in the package, where it would also reach the cases that assert the search
  * fails.
  */
object surplusInScope:
  given [T] => ox.flow.csv.codec.SurplusDataHandler[T] = summon[ox.flow.csv.codec.SurplusDataHandler.Throw[T]]

/** The `@implicitNotFound` messages name an import, which has to be one that exists: it is the first thing most users of this module see,
  * and a path that does not resolve leaves them with nowhere to go. These pin the paths against the objects in `codec.default`.
  */
class FallbackImportHintTest extends AnyFlatSpec with Matchers:

  "the MissingDataFallback hint" should "name an import that resolves" in:
    val msg = typeCheckErrors(
      """
      import ox.flow.csv.surplusInScope.given
      ox.flow.csv.format.Format.Default[ox.flow.csv.FallbackHintRow]
      """
    ).map(_.message).mkString("\n")
    msg should include("No MissingDataFallback instance for Int")
    msg should include("import ox.flow.csv.codec.default.missingDataFallback.given")
    msg should not include "codec.defaults"

  "the NullFallback hint" should "name an import that resolves, and its own type" in:
    val msg = typeCheckErrors(
      """
      import ox.flow.csv.surplusInScope.given
      ox.flow.csv.format.Format.Builder.Rfc4180Strict.withNullString("\\N").build[ox.flow.csv.FallbackHintRow]
      """
    ).map(_.message).mkString("\n")
    msg should include("No NullFallback instance for Int")
    msg should include("import ox.flow.csv.codec.default.nullFallback.given")
    msg should not include "codec.defaults"
    msg should not include "NullData" // the trait was renamed; the message outlived it once
