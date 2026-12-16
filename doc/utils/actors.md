# Actors

Actors in Ox enable invoking methods on an object serially, keeping the behavior as close as possible to a direct 
invocation. That is, even though invocations may happen from multiple threads, they are guaranteed to happen one after 
the other, not concurrently.

Actor invocations are fully type-safe, with minimal overhead. They use [channels](../streaming/channels.md) and 
[scopes](../structured-concurrency/fork-join.md) behind the scenes.

One of the use-cases is integrating with external APIs, which are represented by an object containing mutable state.
Such integrations must be protected and cannot be accessed by multiple threads concurrently.

```{note}
Note that actors as described below are a very basic implementation, covering only some use cases for local 
concurrency. In general, actors are especially useful when working in distributedor clustered systems, or when 
implementing patterns such as event sourcing. For these use-cases, see the [Pekko](https://pekko.apache.org) 
project.
```

An actor can be created given any value (representing the actor's state) using `Actor.create`. This creates a fork in 
the current concurrency scope, and a channel (using the `BufferCapacity` in scope) for scheduling invocations on the 
actor's logic.

The result is an `ActorRef`, using which invocations can be scheduled using either the `ask` or `tell` methods.

## Ask

`ask` sends an invocation to the actor and awaits for a result. For example:

```scala mdoc:compile-only
import ox.supervised
import ox.channels.*

class Stateful:
  private var counter: Int = 0
  def increment(delta: Int): Int =
    counter += delta
    counter

supervised:
  val ref = Actor.create(new Stateful)

  ref.ask(_.increment(5)) // blocks until the invocation completes
  ref.ask(_.increment(4)) // returns 9
```

If a non-fatal exception is thrown by the invocation, it's propagated to the caller, and the actor continues processing
other invocations. Fatal exceptions (e.g. interruptions) are propagated to the enclosing actor's scope, and the actor
closes - trying to create another invocation will throw an exception.

In this approach, actor's internal state usually has to be mutable. For a more functional style, see 
[stateful actors](#stateful-actors) below.

## Tell

It's also possible to schedule an invocation to be processed in the background using `.tell`. This method only blocks
until the invocation can be sent to the actor's channel, but doesn't wait until it's processed.

Note that any exceptions that occur when handling invocations scheduled using `.tell` will be propagated to the actor's
enclosing scope, and will cause the actor to close.

## Close

When creating an actor, it's possible to specify a callback that will be called uninterruptedly before the actor closes.
Such a callback can be used to release any resources held by the actor's logic. It's called when the actor closes, which
includes closing of the enclosing scope:

```scala mdoc:compile-only
import ox.{never, supervised}
import ox.channels.*

class Stateful:
  def work(howHard: Int): Unit = throw new RuntimeException("boom!")
  def close(): Unit = println("Closing")  

supervised:
  val ref = Actor.create(new Stateful, Some(_.close()))

  // fire-and-forget, exception causes the scope to close
  ref.tell(_.work(5)) 
  
  // preventing the scope from closing
  never
```

To stop an actor before its scope ends, call `ref.close()`. Invocations already in the actor's mailbox are processed,
then the close callback runs, and `close()` returns. Later invocations throw a `ChannelClosedException.Done`. The 
enclosing scope isn't affected, unless the actor fails while closing (e.g. a `tell` invocation throws). Then, the
exception is propagated to the scope, and rethrown by `close()`.

## Stateful actors

An actor can also hold an immutable value, which is replaced by functions passed to `ask` and `tell`. Each function 
runs exactly once, on the actor's thread, so it may have side effects. If it throws, the state is left unchanged:

```scala mdoc:compile-only
import ox.supervised
import ox.channels.*

case class Counter(total: Int, calls: Int)

supervised:
  val ref = Actor.stateful(Counter(0, 0))

  ref.tell(c => c.copy(calls = c.calls + 1)) // fire-and-forget
  ref.ask(c => (Counter(c.total + 5, c.calls + 1), c.total + 5)) // returns 5
```
