package ox.flow.csv

import ox.flow.Flow
import ox.flow.csv.CsvRecord.{Comment, HeaderRecord}

import scala.annotation.targetName

/** Lazy data structure that represents data obtainable by parsing CSV:
 * It can be fully empty or contain following elements in order:
 * optionally a Header, preceded by zero or more of its own comments
 * zero or more comments for each [[T]]
 * zero or more [[T]]
 * zero or more trailing comments
 *
 * The header and the comments that precede it are one [[Option]]: with no header there is nothing for those comments to precede, so
 * they are data comments and belong among the rows.
 * */
type HeaderWithComments = (Seq[Comment], HeaderRecord)
type HeaderNoComments = (Seq[Nothing], HeaderRecord)

opaque type CsvFlow[+T] = Flow[(Option[HeaderWithComments], Flow[T | Comment])]

/** Same as [[CsvFlow]] however Header and its comments are always present when stream is nonempty*/
opaque type HeadedCsvFlow[+T] <: CsvFlow[T] = Flow[(Some[HeaderWithComments], Flow[T | Comment])]

/** Same as [[CsvFlow]] however Comments are not possible*/
opaque type PlainCsvFlow[+T] <: CsvFlow[T] = Flow[(Option[HeaderNoComments], Flow[T])]

/** Same as [[HeadedCsvFlow]] however Comments are not possible*/
opaque type PlainHeadedCsvFlow[+T] <: PlainCsvFlow[T] & HeadedCsvFlow[T] = Flow[(Some[HeaderNoComments], Flow[T])]

private[csv] def unsafeFromBacking[T](b: Flow[(Option[HeaderWithComments], Flow[T | Comment])]): CsvFlow[T] = b
private[csv] def unsafeHeaded[T](b: Flow[(Some[HeaderWithComments], Flow[T | Comment])]): HeadedCsvFlow[T] = b
private[csv] def unsafePlain[T](b: Flow[(Option[HeaderNoComments], Flow[T])]): PlainCsvFlow[T] = b
private[csv] def unsafePlainHeaded[T](b: Flow[(Some[HeaderNoComments], Flow[T])]): PlainHeadedCsvFlow[T] = b
/** The backing of a [[CsvFlow]].
  *
  * The inner flow is only valid while the element carrying it is being handled - see [[onData]]. Anything added here that hands that flow
  * out, or defers consuming it past the element's callback, reopens that hazard; the header beside it is an ordinary value and is free of
  * it.
  */
private[csv] def backingOf[T](c: CsvFlow[T]): Flow[(Option[HeaderWithComments], Flow[T | Comment])] = c

/** Data rows with no header and no comments. */
extension [T](c: CsvFlow[T])
  /** Transforms the header slot as a whole - the counterpart of [[onData]].
    *
    * The most general of the header operations, and the one the rest are defined by: `f` sees whether there is a header at all, so it may
    * drop one, add one where there was none, or rewrite its names and comments together.
    */
  def onHeader(f: Option[HeaderWithComments] => Option[HeaderWithComments]): CsvFlow[T] = c.map((h, rows) => (f(h), rows))

  /** Replaces the header, if there is one. */
  def mapHeader(f: HeaderRecord => HeaderRecord): CsvFlow[T] = c.onHeader(_.map((cm, hr) => (cm, f(hr))))

  /** Replaces the comments that precede the header. With no header there are none, and the flow is unchanged. */
  def mapHeaderComments(f: Seq[Comment] => Seq[Comment]): CsvFlow[T] = c.onHeader(_.map((cm, hr) => (f(cm), hr)))

  /** Transforms the data rows as a whole. `f` is handed a description, so any [[Flow]] combinator is fair game, concurrent ones included.
    *
    * The flow `f` receives draws from the parse that produced it, so it is only valid within the invocation of `f` - like the
    * [[ox.flow.FlowEmit]] of [[Flow.usingEmit]], it should not be stored or captured in a closure that outlives that call. Returning it,
    * transformed, is the intended use; running it afterwards finds the parse already torn down. Within `f` any thread may consume it,
    * including forks started there, as long as they finish before `f` returns.
    */
  def onData[U](f: Flow[T | Comment] => Flow[U | Comment]): CsvFlow[U] = c.map((h, rows) => (h, f(rows)))

  /** Applies `f` to every data row, leaving any [[Comment]] among them alone. */
  def mapData[U](f: T => U): CsvFlow[U] =
    onData(_.map {
      case cm: Comment      => cm
      case t: T @unchecked  => f(t)
    })

  /** The comments before the header, then the header, then the data rows - the file's own order, so `zipWithIndex` counts lines. */
  def toFlow: Flow[Comment | HeaderRecord | T] =
    c.flatMap: (header, rows) =>
      val head: Flow[Comment | HeaderRecord | T] =
        header.fold(Flow.empty)((comments, h) => Flow.fromIterable(comments).concat(Flow.fromValues(h)))
      head.concat(rows)

  /** The header and the comments that precede it, if there is one.
    *
    * Unlike the rows handed to [[onData]], what comes out here is an ordinary immutable value, read before it was emitted - it may be kept
    * and used for as long as you like.
    */
  def takeHeader: Flow[Option[HeaderWithComments]] = c.map((h, _) => h)

  /** The data rows alone, with the header and its comments dropped. */
  def dropHeader: Flow[T | Comment] = c.flatMap((_, rows) => rows)

  def mergeData[X](other: CsvFlow[X]): CsvFlow[T | X | Comment] = c.onData(thisData => thisData.prepend(other.dropHeader))
end extension

extension [T](c: HeadedCsvFlow[T])
  /** As [[CsvFlow.onHeader]], keeping the header's presence in the type: there is one either side, so `f` deals in the header itself
    * rather than an [[Option]] of it. Use the [[CsvFlow]] form, by widening, to drop it.
    */
  @targetName("onHeaderHeaded")
  def onHeader(f: HeaderWithComments => HeaderWithComments): HeadedCsvFlow[T] = c.map((h, rows) => (Some(f(h.value)), rows))

  /** As [[CsvFlow.mapHeader]], keeping the header's presence in the type. */
  @targetName("mapHeaderHeaded")
  def mapHeader(f: HeaderRecord => HeaderRecord): HeadedCsvFlow[T] = c.onHeader((cm, hr) => (cm, f(hr)))

  /** As [[CsvFlow.mapHeaderComments]], keeping the header's presence in the type. */
  @targetName("mapHeaderCommentsHeaded")
  def mapHeaderComments(f: Seq[Comment] => Seq[Comment]): HeadedCsvFlow[T] = c.onHeader((cm, hr) => (f(cm), hr))

  /** As [[CsvFlow.takeHeader]] - always there, so no [[Option]]. */
  @targetName("takeHeaderHeaded")
  def takeHeader: Flow[HeaderWithComments] = c.map((h, _) => h.value)

  /** As [[CsvFlow.onData]], keeping the header's presence in the type. */
  @targetName("onDataHeaded")
  def onData[U](f: Flow[T | Comment] => Flow[U | Comment]): HeadedCsvFlow[U] = c.map((h, rows) => (h, f(rows)))

  /** As [[CsvFlow.mapData]], keeping the header's presence in the type. */
  @targetName("mapDataHeaded")
  def mapData[U](f: T => U): HeadedCsvFlow[U] =
    c.onData(_.map { case cmt: Comment => cmt; case t: T @unchecked => f(t) })

end extension

extension [T](c: PlainCsvFlow[T])
  /** As [[CsvFlow.mapData]]; with no comment marker the rows are `T` alone, so `f` sees no [[Comment]]. */
  @targetName("mapDataPlain")
  def mapData[U](f: T => U): PlainCsvFlow[U] = c.map((h, rows) => (h, rows.map(f)))

  /** As [[CsvFlow.onData]], over rows that carry no comments. */
  @targetName("onDataPlain")
  def onData[U](f: Flow[T] => Flow[U]): PlainCsvFlow[U] = c.map((h, rows) => (h, f(rows)))

  /** As [[CsvFlow.onHeader]], keeping the absence of comments in the type: `f` neither receives nor may return any. */
  @targetName("onHeaderPlain")
  def onHeader(f: Option[HeaderNoComments] => Option[HeaderNoComments]): PlainCsvFlow[T] = c.map((h, rows) => (f(h), rows))

  /** As [[CsvFlow.mapHeader]], keeping the absence of comments in the type. */
  @targetName("mapHeaderPlain")
  def mapHeader(f: HeaderRecord => HeaderRecord): PlainCsvFlow[T] = c.onHeader(_.map((cm, hr) => (cm, f(hr))))

  /** As [[CsvFlow.takeHeader]], with no comments to carry. */
  @targetName("takeHeaderPlain")
  def takeHeader: Flow[Option[HeaderNoComments]] = c.map((h, _) => h)

  /** The data rows alone - no [[Comment]] can be among them. */
  @targetName("dropHeaderPlain")
  def dropHeader: Flow[T] = c.flatMap((_, rows) => rows)

  /** The header first, if there is one, then the data rows. */
  @targetName("toFlowPlain")
  def toFlow: Flow[HeaderRecord | T] =
    c.flatMap((header, rows) => header.fold(rows)((_, h) => rows.prepend(Flow.fromValues(h))))
end extension

extension [T](c: PlainHeadedCsvFlow[T])
  /** As [[PlainCsvFlow.mapData]], keeping both narrowings. */
  @targetName("mapDataPlainHeaded")
  def mapData[U](f: T => U): PlainHeadedCsvFlow[U] = c.map((h, rows) => (h, rows.map(f)))

  /** As [[PlainCsvFlow.onData]], keeping both narrowings. */
  @targetName("onDataPlainHeaded")
  def onData[U](f: Flow[T] => Flow[U]): PlainHeadedCsvFlow[U] = c.map((h, rows) => (h, f(rows)))

  /** As [[CsvFlow.onHeader]], keeping both narrowings. Declared here too: inheriting it from both [[PlainCsvFlow]] and [[HeadedCsvFlow]]
    * would be ambiguous.
    */
  @targetName("onHeaderPlainHeaded")
  def onHeader(f: HeaderNoComments => HeaderNoComments): PlainHeadedCsvFlow[T] = c.map((h, rows) => (Some(f(h.value)), rows))

  /** As [[CsvFlow.takeHeader]], keeping both narrowings: always there, and with no comments. Declared here too, since inheriting it from
    * both [[PlainCsvFlow]] and [[HeadedCsvFlow]] would be ambiguous.
    */
  @targetName("takeHeaderPlainHeaded")
  def takeHeader: Flow[HeaderNoComments] = c.map((h, _) => h.value)

  /** As [[HeadedCsvFlow.mapHeader]], keeping both narrowings. */
  @targetName("mapHeaderPlainHeaded")
  def mapHeader(f: HeaderRecord => HeaderRecord): PlainHeadedCsvFlow[T] = c.onHeader((cm, hr) => (cm, f(hr)))
end extension

/** Builds a [[CsvFlow]] and its narrower forms.
  *
  * The four share one backing, and the narrowings are ordinary subtyping on it: `Some` for a header that is always there, `Nil.type` for
  * comments that cannot occur, which also keeps [[CsvRecord.Comment]] out of the data rows. The header's comments sit inside its
  * `Option`: with no header there is nothing for them to precede, so such comments are data comments and belong among the rows.
  *
  * They are closed on purpose. The backing is a one-element flow whose rows draw from the same parse as the header, so they are only
  * valid while that element is being handled, and nothing hands them out. Closing them also keeps the type through a pipeline, where a
  * `Flow` subtype would inherit `buffer` and the rest and widen on the first call. An operation returns the type it is declared on, so
  * each of the four declares the ones worth preserving; `toFlow` is the way out, flattening in file order so `zipWithIndex` counts lines.
  */
object CsvFlow:
  def of[T](rows: Flow[T]): PlainCsvFlow[T] = Flow.fromValues((None, rows))

  /** A header, then the data rows. */
  def of[T](header: HeaderRecord, rows: Flow[T]): PlainHeadedCsvFlow[T] = Flow.fromValues((Some((Nil, header)), rows))

  /** Comments, then a header, then the data rows, which may carry comments of their own. */
  def of[T](comments: Seq[Comment], header: HeaderRecord, rows: Flow[T | Comment]): HeadedCsvFlow[T] =
    Flow.fromValues((Some((comments, header)), rows))

  /** Reads a loose flow as CSV: a leading [[HeaderRecord]] becomes the header, everything else is data.
    *
    * Total - no shape of `Flow[HeaderRecord | T]` is rejected. A first element that is not a header means the stream has none, and a
    * later [[HeaderRecord]] is dropped rather than passed off as a data row, which is what makes this safe where a cast would not be.
    *
    * `f` is read as far as its first element to decide, then again for the rows, so it has to be re-runnable - the usual case for a flow
    * assembled in memory, which is what this is for. A parsed stream comes from the format instead.
    */
  def fromFlowFiltered[T](f: Flow[HeaderRecord | T]): PlainCsvFlow[T] =
    Flow.usingEmit: emit =>
      val header = f.take(1).runToList().headOption.collect { case h: HeaderRecord => h }
      val rows = (if header.isDefined then f.drop(1) else f).collect { case t if !t.isInstanceOf[HeaderRecord] => t.asInstanceOf[T] }
      emit((header.map((Nil, _)), rows))

  /** Reads a loose flow as a headed CSV stream: the first element must be the header, the rest are data rows.
    *
    * Unsafe because `Flow[HeaderRecord | T]` admits shapes this type does not. A first element that is not a [[HeaderRecord]] is a
    * [[CsvException.FormatViolationException.MissingHeader]], and a later [[HeaderRecord]] is dropped as in [[fromFlowFiltered]], which
    * is the one to use where a header is optional.
    *
    * An empty `f` yields an empty stream - a headed stream with no content, not a missing header.
    *
    * @throws CsvException.FormatViolationException.MissingHeader
    *   if the first element is a data row rather than a header
    */
  def unsafeFromFlow[T](f: Flow[HeaderRecord | T]): PlainHeadedCsvFlow[T] =
    Flow.usingEmit: emit =>
      f.take(1).runToList().headOption match
        case None                  => () // nothing at all: an empty headed stream, not a missing header
        case Some(h: HeaderRecord) =>
          emit((Some((Nil, h)), f.drop(1).collect { case t if !t.isInstanceOf[HeaderRecord] => t.asInstanceOf[T] }))
        case Some(_) => throw CsvException.FormatViolationException.MissingHeader()
