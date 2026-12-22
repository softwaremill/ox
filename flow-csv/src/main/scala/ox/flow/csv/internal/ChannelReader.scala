package ox.flow.csv.internal

import ox.channels.{ChannelClosed, Source}

import java.io.Reader
import java.util.concurrent.atomic.AtomicReference

/** Thrown by [[ChannelReader]] when the flow producing the text fails; the cause is rethrown as is, once out of the parser. */
private[csv] final class UpstreamException(cause: Throwable) extends RuntimeException(cause)

/** Reads the text elements received from `ch` as one continuous stream of characters.
  *
  * When the flow producing the text fails, it sets `upstreamFailure` before closing `ch` as done. The failure is then thrown once all the
  * text sent before is read, rather than the end of the stream being reported.
  *
  * @param escape
  *   The escape character of the format, if any.
  */
private[csv] class ChannelReader(ch: Source[String], upstreamFailure: AtomicReference[Throwable], escape: Option[Char]) extends Reader:
  private var buffer = ""
  private var bufferPos = 0
  private var done = false
  private var last: Char = 0
  private var beforeLast: Char = 0

  override def read(cbuf: Array[Char], off: Int, len: Int): Int =
    if len == 0 then 0
    else
      while bufferPos >= buffer.length && !done do
        ch.receiveOrClosed() match
          case ChannelClosed.Done     => done = true
          case e: ChannelClosed.Error => throw UpstreamException(e.reason)
          case s: String              =>
            buffer = s
            bufferPos = 0
      end while
      if done then
        val failure = upstreamFailure.get()
        if failure == null then -1
        // After a line break, the parser looks ahead for a \n, to recognise \r\n. Providing it completes the record just as the \r would,
        // so that it's emitted before the failure. An escaped \r isn't a line break: there, the record must not be completed.
        else if last == '\r' && !escape.contains(beforeLast) then
          beforeLast = last
          last = '\n'
          cbuf(off) = '\n'
          1
        else throw UpstreamException(failure)
        end if
      else
        val n = math.min(len, buffer.length - bufferPos)
        buffer.getChars(bufferPos, bufferPos + n, cbuf, off)
        bufferPos += n
        beforeLast = if n >= 2 then buffer(bufferPos - 2) else last
        last = buffer(bufferPos - 1)
        n
      end if
  end read

  // the channel is owned by the scope that created it
  override def close(): Unit = ()
end ChannelReader
