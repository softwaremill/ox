package ox.flow.csv

import ox.flow.Flow

import scala.annotation.targetName

/** Lazy data structure that represents data records [[T]] parsed from CSV*/
opaque type CsvFlow[+T] <: HeadedOptCsvFlow[T] = Flow[(None.type, Flow[T])]

/** Like [[CsvFlow]] but with [[Header]]
 *  can be [[Flow.empty]] or contain elements in order:
 *  - [[Header]]
 *  - zero or more [[T]]
 * */
opaque type HeadedCsvFlow[+T] <: HeadedOptCsvFlow[T] & HeadedFullCsvFlow[T] = Flow[(Some[Header], Flow[T])]

/** Like [[CsvFlow]] but with optional [[Header]]
 *  can be [[Flow.empty]] or contain elements in order:
 *  - optional [[Header]]
 *  - zero or more [[T]]
 * */
opaque type HeadedOptCsvFlow[+T] <: FullCsvFlow[T] = Flow[(Option[Header], Flow[T])]

/** Like [[HeadedCsvFlow]] but allowing [[Comment]]
 * It can be [[Flow.empty]] or contain following elements in order:
 * [[Header]] or [[CommentedHeader]]
 * - zero or more comments for each [[T]]
 * - zero or more [[T]]
 * - zero or more trailing comments
 * */
opaque type HeadedFullCsvFlow[+T] <: FullCsvFlow[T] = Flow[(Some[HeaderLike], Flow[T | Comment])]

/** Like [[HeadedCsvFlow]] but [[Header]] is optional
 * It can be [[Flow.empty]] or contain following elements in order:
 * - optional [[Header]] or [[CommentedHeader]]
 * - zero or more [[T]]
 * - zero or more trailing comments
 * - zero or more comments for each [[T]]
 * */
opaque type FullCsvFlow[+T] = Flow[(Option[HeaderLike], Flow[T | Comment])]

/** Builds any of the five, choosing the one the arguments describe: the narrowest type that fits is what comes back, so a header
  * passed as a value gives a headed flow and the same header in an [[Option]] gives one that may have none.
  */
object CsvFlow:
  def apply[T](data: Flow[T]): CsvFlow[T] = Flow.fromValues((None, data))

  def apply[T](header: Header, data: Flow[T]): HeadedCsvFlow[T] = Flow.fromValues((Some(header), data))

  def apply[T](header: Option[Header], data: Flow[T]): HeadedOptCsvFlow[T] = Flow.fromValues((header, data))

  def apply[T](header: HeaderLike, data: Flow[T | Comment]): HeadedFullCsvFlow[T] = Flow.fromValues((Some(header), data))

  @targetName("applyOptionalHeaderLike")
  def apply[T](header: Option[HeaderLike], data: Flow[T | Comment]): FullCsvFlow[T] = Flow.fromValues((header, data))

  def apply[T](comments: Seq[Comment], header: Header, data: Flow[T | Comment]): HeadedFullCsvFlow[T] =
    apply(if comments.isEmpty then header else CommentedHeader(comments, header.names), data)

  private[csv] def wrap[T](b: Flow[(None.type, Flow[T])]): CsvFlow[T] = b
  private[csv] def unsafeValue[T](c: CsvFlow[T]): Flow[(None.type, Flow[T])] = c
object HeadedOptCsvFlow:
  private[csv] def wrap[T](b: Flow[(Option[Header], Flow[T])]): HeadedOptCsvFlow[T] = b
  private[csv] def unsafeValue[T](c: HeadedOptCsvFlow[T]): Flow[(Option[Header], Flow[T])] = c

object HeadedCsvFlow:
  private[csv] def wrap[T](b: Flow[(Some[Header], Flow[T])]): HeadedCsvFlow[T] = b
  private[csv] def unsafeValue[T](c: HeadedCsvFlow[T]): Flow[(Some[Header], Flow[T])] = c

extension [T](c: CsvFlow[T])
  /** As [[FullCsvFlow.transform]], over data that have no header beside them: `f` deals in the data alone. */
  @targetName("transformData")
  def transform[U](f: Flow[T] => Flow[U]): CsvFlow[U] = c.map((h, data) => (h, f(data)))

  /** The data data - there is no header to come first, so this is the data themselves. */
  @targetName("toFlowData")
  def toFlow: Flow[T] = c.flatMap((_, data) => data)
end extension
  
extension [T](c: HeadedCsvFlow[T])
  @targetName("transformPlainHeaded")
  def transform[U](f: ((Header, Flow[T])) => (Header, Flow[U])): HeadedCsvFlow[U] =
    c.map((h, data) => { val (h2, r2) = f((h.value, data)); (Some(h2), r2) })

  /** The header, then the data data. */
  @targetName("toFlowPlainHeaded")
  def toFlow: Flow[Header | T] = c.flatMap((h, data) => data.prepend(Flow.fromValues(h.value)))
end extension

extension [T](c: HeadedOptCsvFlow[T])
  @targetName("transformPlain")
  def transform[U](f: ((Option[Header], Flow[T])) => (Option[Header], Flow[U])): HeadedOptCsvFlow[U] =
    c.map(f)

  @targetName("toFlowPlain")
  def toFlow: Flow[Header | T] =
    c.flatMap((header, data) => header.fold(data)(h => data.prepend(Flow.fromValues(h))))
end extension



extension [T](c: HeadedFullCsvFlow[T])
  @targetName("transformHeaded")
  def transform[U](f: ((HeaderLike, Flow[T | Comment])) => (HeaderLike, Flow[U | Comment])): HeadedFullCsvFlow[U] =
    c.map((h, data) => { val (h2, r2) = f((h.value, data)); (Some(h2), r2) })

  @targetName("toFlowHeaded")
  def toFlow: Flow[Comment | Header | T] =
    c.flatMap: (header, data) =>
      val h = header.value
      Flow.fromIterable(h.comments).concat(Flow.fromValues(Header(h.names))).concat(data)
end extension

extension [T](c: FullCsvFlow[T])
  def transform[U](f: ((Option[HeaderLike], Flow[T | Comment])) => (Option[HeaderLike], Flow[U | Comment])): FullCsvFlow[U] =
    c.map(f)

  def toFlow: Flow[Comment | Header | T] =
    c.flatMap: (header, data) =>
      val head: Flow[Comment | Header | T] =
        header.fold(Flow.empty)(h => Flow.fromIterable(h.comments).concat(Flow.fromValues(Header(h.names))))
      head.concat(data)
end extension



