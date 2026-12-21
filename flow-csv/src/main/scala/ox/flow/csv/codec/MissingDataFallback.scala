package ox.flow.csv.codec

/** The value of a field which has no cell: either the record is shorter than expected (ragged), or the header doesn't name the field.
  *
  * Optional: derived decoders use the field's default value if there is one, otherwise a `MissingDataFallback` if one is in scope, and
  * otherwise fail to decode the record. Provided for `Option`s (as `None`); defaults for other basic types can be imported using
  * `import ox.flow.csv.codec.default.missingDataFallback.given`.
  */
trait MissingDataFallback[+T]:
  def missingFallback: T

object MissingDataFallback:
  def apply[T](value: => T): MissingDataFallback[T] = new MissingDataFallback[T]:
    def missingFallback: T = value

  given [T] => MissingDataFallback[Option[T]] = MissingDataFallback(None)
