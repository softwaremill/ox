package ox.flow.csv.codec

/** The value of a field, whose cell matched the format's null string.
  *
  * Required by derived decoders for every field, when reading a format which defines a null string. Provided for `Option`s (as `None`);
  * defaults for other basic types can be imported using `import ox.flow.csv.codec.default.nullFallback.given`.
  */
@scala.annotation.implicitNotFound(
  """No NullFallback[${T}] available. The format defines a null string, so a value must be provided for each field when its cell is null:
  1. change the field type to Option[${T}], or
  2. import defaults for basic types: import ox.flow.csv.codec.default.nullFallback.given, or
  3. provide your own: given NullFallback[${T}] = NullFallback(...)"""
)
trait NullFallback[+T]:
  def nullFallback: T
end NullFallback

object NullFallback:
  def apply[T](value: => T): NullFallback[T] = new NullFallback[T]:
    def nullFallback: T = value

  given [T] => NullFallback[Option[T]] = NullFallback(None)
