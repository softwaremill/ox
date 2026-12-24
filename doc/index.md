# Ox

Safe direct-style streaming, concurrency and resiliency for Scala.
For Scala 3. On the JVM, requires JDK 21+. Experimental support for Scala Native.

To start using Ox, add the `com.softwaremill.ox::core:@VERSION@` [dependency](info/dependency.md) to your project. 
Then, take a look at the tour of Ox, or follow one of the topics listed in the menu to get to know Ox's API!

In addition to this documentation, ScalaDocs can be browsed at [https://javadoc.io](https://www.javadoc.io/doc/com.softwaremill.ox).

```{include} tour.md
```

## Table of contents

```{eval-rst}

.. toctree::
   :maxdepth: 2
   :caption: Project info

   info/community-support
   info/dependency
   info/scope
   info/ai

.. toctree::
   :maxdepth: 2
   :caption: Basics
   
   tour
   basics/direct-style
   basics/error-handling

.. toctree::
   :maxdepth: 2   
   :caption: High-level concurrency
   
   high-level-concurrency/par
   high-level-concurrency/race
   high-level-concurrency/collections
   high-level-concurrency/timeout

.. toctree::
   :maxdepth: 2   
   :caption: Structured concurrency
   
   structured-concurrency/index
   structured-concurrency/fork-join
   structured-concurrency/error-handling-scopes
   structured-concurrency/fork-local
   structured-concurrency/interruptions

.. toctree::
   :maxdepth: 2
   :caption: Streaming

   streaming/index
   streaming/flows
   streaming/io
   streaming/json
   streaming/csv
   streaming/channels
   streaming/transforming-channels
   streaming/selecting-from-channels
   streaming/errors
   streaming/backpressure
   
.. toctree::
   :maxdepth: 2   
   :caption: Scheduling

   scheduling/retries
   scheduling/repeat
   scheduling/scheduled

.. toctree::
   :maxdepth: 2   
   :caption: Resiliency & utilities
   
   utils/oxapp
   utils/rate-limiter
   utils/resources
   utils/control-flow
   utils/compute-intensive
   utils/actors
   utils/circuit-breaker
   utils/utility

.. toctree::
   :maxdepth: 2
   :caption: Integrations

   integrations/kafka
   integrations/mdc-logback
   integrations/cron4s
   integrations/otel-context
   integrations/otel-tracing
   integrations/tapir
   integrations/sttp-client

.. toctree::
   :maxdepth: 2
   :caption: Other topics
   
   other/stability
   other/links
   other/dictionary
   other/best-practices
   other/performance
   other/compare-gears
   other/compare-funeff
