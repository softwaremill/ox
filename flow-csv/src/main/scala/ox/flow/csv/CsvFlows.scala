package ox.flow.csv

import ox.flow.Flow

import scala.annotation.targetName

/** Lazy data structure that represents data obtainable by parsing CSV:
 * It can be fully empty or contain following elements in order:
 * [[Header]] or [[CommentedHeader]] or, representing absence - [[NoHeader]]
 * zero or more comments for each [[T]]
 * zero or more [[T]]
 * zero or more trailing comments
 *
 * */
opaque type CsvFlow[+T] = Flow[(Option[HeaderLike], Flow[T | Comment])]

/** As [[CsvFlow]], where a header is always there once the stream is non-empty. */
opaque type HeadedCsvFlow[+T] <: CsvFlow[T] = Flow[(Some[HeaderLike], Flow[T | Comment])]

/** As [[CsvFlow]], where no comment can occur: neither before the header nor among the rows. */
opaque type PlainCsvFlow[+T] <: CsvFlow[T] = Flow[(Option[Header], Flow[T])]

/** As [[HeadedCsvFlow]] and [[PlainCsvFlow]] together: a header always, and no comments either side. */
opaque type PlainHeadedCsvFlow[+T] <: PlainCsvFlow[T] & HeadedCsvFlow[T] = Flow[(Some[Header], Flow[T])]

/** Data rows alone: no header, and no comment either side.
  *
  * It narrows [[PlainCsvFlow]] by fixing the header to [[None]], so it is a sibling of [[PlainHeadedCsvFlow]] rather than something
  * below it - the two are disjoint, since one has a header always and the other never. It is not under [[HeadedCsvFlow]] for the
  * same reason: there is no header here to be always present.
  */
opaque type DataCsvFlow[+T] <: PlainCsvFlow[T] = Flow[(None.type, Flow[T])]

/** Builds any of the five, choosing the one the arguments describe: the narrowest type that fits is what comes back, so a header
  * passed as a value gives a headed flow and the same header in an [[Option]] gives one that may have none.
  */
object CsvFlow:
  /** The rows alone, as a stream that has no header to speak of.
    *
    * @note
    *   This emits its pair whether or not `rows` turns out to be empty, unlike a parse, which has no first record to carry one
    *   beside and so emits nothing. Normalising here would mean pulling `rows` to see, which a single-pass source - a Kafka topic,
    *   say - cannot afford: the pull would consume the record, and reading the flow again would not get it back.
    */
  def apply[T](rows: Flow[T]): DataCsvFlow[T] = Flow.fromValues((None, rows))

  /** A header, then the rows. */
  def apply[T](header: Header, rows: Flow[T]): PlainHeadedCsvFlow[T] = Flow.fromValues((Some(header), rows))

  /** Rows under a header that may or may not be there. */
  def apply[T](header: Option[Header], rows: Flow[T]): PlainCsvFlow[T] = Flow.fromValues((header, rows))

  /** A header of either kind, then rows that may carry comments of their own. */
  def apply[T](header: HeaderLike, rows: Flow[T | Comment]): HeadedCsvFlow[T] = Flow.fromValues((Some(header), rows))

  /** As above, where the header may be absent. */
  @targetName("applyOptionalHeaderLike")
  def apply[T](header: Option[HeaderLike], rows: Flow[T | Comment]): CsvFlow[T] = Flow.fromValues((header, rows))

  /** Comments, then a header, then the rows. With no comments the header stands alone. */
  def apply[T](comments: Seq[Comment], header: Header, rows: Flow[T | Comment]): HeadedCsvFlow[T] =
    apply(if comments.isEmpty then header else CommentedHeader(comments, header.names), rows)

  /** Reads a loose flow as CSV: a leading [[Header]] becomes the header, everything else is data.
    *
    * Total - no shape of `Flow[Header | T]` is rejected. A first element that is not a header means the stream has none, and a later
    * [[Header]] is dropped rather than passed off as a data row, which is what makes this safe where a cast would not be.
    *
    * `f` is read as far as its first element to decide, then again for the rows, so it has to be re-runnable - the usual case for a
    * flow assembled in memory, which is what this is for. A parsed stream comes from the format instead.
    */
  def fromFlowFiltered[T](f: Flow[Header | T]): PlainCsvFlow[T] =
    Flow.usingEmit: emit =>
      val header = f.take(1).runToList().headOption.collect { case h: Header => h }
      val rows = (if header.isDefined then f.drop(1) else f).collect { case t if !t.isInstanceOf[Header] => t.asInstanceOf[T] }
      emit((header, rows))

object PlainCsvFlow:
  private[csv] def wrap[T](b: Flow[(Option[Header], Flow[T])]): PlainCsvFlow[T] = b
  private[csv] def unsafeValue[T](c: PlainCsvFlow[T]): Flow[(Option[Header], Flow[T])] = c

object PlainHeadedCsvFlow:
  private[csv] def wrap[T](b: Flow[(Some[Header], Flow[T])]): PlainHeadedCsvFlow[T] = b
  private[csv] def unsafeValue[T](c: PlainHeadedCsvFlow[T]): Flow[(Some[Header], Flow[T])] = c

object DataCsvFlow:
  private[csv] def wrap[T](b: Flow[(None.type, Flow[T])]): DataCsvFlow[T] = b
  private[csv] def unsafeValue[T](c: DataCsvFlow[T]): Flow[(None.type, Flow[T])] = c

extension [T](c: CsvFlow[T])
  /** Rewrites each pair - its header, its rows, or both - keeping the type it was called on.
    *
    * The header arrives as an [[Option]] here, since this shape may have none; the headed shapes hand `f` the header itself.
    *
    * @note
    *   The rows are only valid while the pair carrying them is being handled, so `f` should return them transformed rather than let
    *   them out. Running them after `f` has returned finds the parse already torn down.
    */
  def transform(f: ((Option[HeaderLike], Flow[T | Comment])) => (Option[HeaderLike], Flow[T | Comment])): CsvFlow[T] =
    c.map(f)

  /** The comments before the header, then the header, then the data rows - the file's own order, so `zipWithIndex` counts lines. */
  def toFlow: Flow[Comment | Header | T] =
    c.flatMap: (header, rows) =>
      val head: Flow[Comment | Header | T] =
        header.fold(Flow.empty)(h => Flow.fromIterable(h.comments).concat(Flow.fromValues(Header(h.names))))
      head.concat(rows)
end extension

extension [T](c: HeadedCsvFlow[T])
  /** As [[CsvFlow.transform]], keeping the header's presence in the type - and there is always one, so `f` sees every pair. */
  @targetName("transformHeaded")
  def transform(f: ((HeaderLike, Flow[T | Comment])) => (HeaderLike, Flow[T | Comment])): HeadedCsvFlow[T] =
    c.map((h, rows) => { val (h2, r2) = f((h.value, rows)); (Some(h2), r2) })

  /** As [[CsvFlow.toFlow]], and there is always a header to come first, so neither case is empty. */
  @targetName("toFlowHeaded")
  def toFlow: Flow[Comment | Header | T] =
    c.flatMap: (header, rows) =>
      val h = header.value
      Flow.fromIterable(h.comments).concat(Flow.fromValues(Header(h.names))).concat(rows)
end extension

extension [T](c: PlainCsvFlow[T])
  /** As [[CsvFlow.transform]], over a stream that carries no comments. */
  @targetName("transformPlain")
  def transform(f: ((Option[Header], Flow[T])) => (Option[Header], Flow[T])): PlainCsvFlow[T] =
    c.map(f)

  /** The header first, if there is one, then the data rows - no [[Comment]] can be among them. */
  @targetName("toFlowPlain")
  def toFlow: Flow[Header | T] =
    c.flatMap((header, rows) => header.fold(rows)(h => rows.prepend(Flow.fromValues(h))))
end extension

extension [T](c: PlainHeadedCsvFlow[T])
  /** As [[CsvFlow.transform]], keeping both narrowings. */
  @targetName("transformPlainHeaded")
  def transform(f: ((Header, Flow[T])) => (Header, Flow[T])): PlainHeadedCsvFlow[T] =
    c.map((h, rows) => { val (h2, r2) = f((h.value, rows)); (Some(h2), r2) })

  /** The header, then the data rows. */
  @targetName("toFlowPlainHeaded")
  def toFlow: Flow[Header | T] = c.flatMap((h, rows) => rows.prepend(Flow.fromValues(h.value)))
end extension

extension [T](c: DataCsvFlow[T])
  /** As [[CsvFlow.transform]], over rows that have no header beside them: `f` deals in the rows alone. */
  @targetName("transformData")
  def transform(f: Flow[T] => Flow[T]): DataCsvFlow[T] = c.map((h, rows) => (h, f(rows)))

  /** The data rows - there is no header to come first, so this is the rows themselves. */
  @targetName("toFlowData")
  def toFlow: Flow[T] = c.flatMap((_, rows) => rows)
end extension
