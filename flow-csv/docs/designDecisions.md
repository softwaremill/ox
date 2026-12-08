1. We dont mark ragged rows in output type of format (raw format)
Essentially any field can be missing even without raffwd rows (for positional deciding ,first one can), for name based all can be missing.
But distinguishing them is buying not much and cost separate decoder per positional and non-positional
2. Decoder only touches data ,for header Treatment we can have just a user code or simple Functions, we don't need decoder for them - decoder is useful if it needs implicits per type and deriverarion, this also means that comments are not needed to be handled by decoder implicits ,it can be just contramap on decoder ,or map.

3. Default decoder:
   Works for product (or sized basically)
   Can require nullhandling from type classes
   Can require missing handling from type classes (because product is sized and for name based decoders name may be missing from header in file)
   All of these allow also throwing ,eg user can inolement null handler [T] = throw Ex
   We also provide decoder which can handle commented into commented for convenience,commented is just generic case class ,however this is just convenience because user can map or contramap decoder. Decoder Responsibility ends at deriverarion at field level , things that alter whole row or use header or operate on decoder.Out type can be just done by user or Functions or combinatorics on decided data or decoders map or contramap.

4. Formats encode Properties into data - -in param of decoder CsvRowDecoder[-In,+Out] (eg IArray[NullT | String], this guides user defined decoders what they need to handle for particular firmat representation, enables more capable decoders to handle more precise data and enables decoders variance.
   NullT is lib defined type which is imitation of explicit nulls , is matchable ,is not restricting bimber of Alternative like option : none or some (union leaves open path for things like Array[T | NullT | Missing] Union support subtyping and covariance naturally without restricting number of combinations and leaving place open for extension to bugger unions). Since this representaions will be only used by custom written decoders or low level apis it's ok to require from user to be a bit advanced and use proper pattern matching like unchecked on last scruntee.

RowDecoder is typed simply [-In,+Out] ,but formats produce data that require specific In ,like IArray[NullT|String] that deriverarion will need to inolement. Out can be declared by user and inferred by fact that there is only one decoder with particular out in implicits scope (one prioritized) (path dependent typing).
Default decoder - library provides default decoder for Products , it's impl is decomposing handling as customisable by type classes : null handler, missing handler  ,and plain data handler ,all are type classes defined per field name N, and field type F (Also row specific handling is prioritized ,like default argument on field of particular field in case class ,or possibly annotation), user can choose his field type to lose information or keep it (eg option will keep info about null,which in option naturally maps to None) TBd: should option also handle Missing by default ? Should default argument handle nullT by default ?

5. Matching names
   We enable mapping/matching  arbitrary columns by name similar to fs2, by providing an seq , columns will be bound to names and then we will put them to apropriate case class field ,we can then build some high level apis ableound it that derive names mapping using case classes or static data like name mapping by annotation on case class etc. TBd how to implement, one way is ,actually it can be arbitrary Function from int to int ,which can express anything ,and we expose high level apis that specialize or derive this Function, APIs might include validation of inputs. ,implementing name mapping becomes trivial then because it's just applying Function to each index of raw data to compose new Array for every row before decoding to case class repr. Reordering of columns can be done by such Function ,Function is essentially a map there. Deriving name mapping also, it's just deriving indices mapping from name mapping.

6 predefined formats they define a shape of data that particular tools can produce, some tools can have nulls ,some not, some can allow comments,some by default emit a header as first record. These predefined formats emit format shape which is:
Roughly of form flow[(header | Nothing | header or data,flow of data)]
Where first elem of tuple is representation of first row ,some formats are emitting header ,predefined formats correapond to particular tools default export behavior, that's how we can know that first row is header or data in some cases ,in some cases it's undecided so we tag a type that it's ambiguous (user need to chose ),if we are sure took emit a only data ,it's first component of tuple is Nothing, or it's just Flow [data] - tbd.

Such repr is unsafe,because it partially runs flow underneath through a channel, it's possible to do it ,however resulting Structure is not fully safe
Inner flow is one shot,not pure description
Running outer flow is not sound ,if we run outer flow and want to pass inner one around ,we will get error or silent trim of data
This could be handled by requiring ox context ,but this would tie flow to this context and such flow could not be passed freely around as description of compilation, (we could also expose tuple directly under ox context , it then  could be wrapped by user back  into a flow to enable passig around ,but this is quite unsafe , some ways of wrapping work ,some of them silently trim data ,some throw channel closed exceptions, this is unsafe and amount of ways that user can do a mistake is too large, note: capture checking can eliminate all of these ,however to fully handle it properly we need also separation checking (inner flow is one time run only)), it's even hard to document what is wrong,and is counterintuitive.

Opaques enable safety by wrapping partially unwound Stream and expose Operations that are safe. We guarantee safety by callback style methods that give access to inner flow and first row, while providing safety (well it's still unsafe if user try to capture inner flow from callback ,but scala users are well educated not to do it , and it's case in any flow API or effect API)

Also opaque aliases are designed in such a way that they are subtyping each other in such a way that Functions handling wider types can handle narrower , this also provides better support for variance.

These shapes also provide Function access to decomposed element in scope of ox which is to be documented. But user calling such Function will be directed by it's documentation which was impossible to do with generic def parse(in)(fmt:format[repr]):repr
Because in some cases repr is just a simple flow without header. So documenting it in place of such generic Function would over document repr that don't follow documentation, having dedicated Function per shape brings documentation closer to caller and we don't document functions that don't need it.
More over some representaions are as simple as flow of data , which is fully safe and don't have tuple like shape, so running them would not even require ox , we could abstract repr so staje it return ox?=> Repr but in generic method where repr is from format it's confusing ,and even to call such Function we need two step invitation for compiler to type properly,and sometimes it is not possible to ascript resulting value with type annotation. Which is confusing too much .

7. Builder dsl, for user custom formats that can use typed builder dsl that derives shape of data from phantom types that builder accumulates.
   Eg. Builder.seed.withnullstring(...) creates a builder [S] where S are Settings - intersection of properties that user declared. When called build , builder validates and build shape from Settings
   Eg :
   Builder.seed.withnullstring(...).withcommwntmarker(..).withFirstLineAsHeader
   Stores S =:= HasNulls&HasComments&FirstLine[Header]

And when built it builds format
Format:
type Repr = Flow[(Header,Flow[Maybe commented[NonEmptyChunk[NullT |String]])
Where MaybeCommented[T] = T | Commented[T]
And commented[T](comment:Seq[String],T)

Every predefined format is expressible using builder dsl starting from Builder.seed.

Every predefined format has correaponding builder which allows for easy altering predefined formats.

So format defines raw data and allows user to declare how to treat data (null String , quoting , first line treatment , comment marker ) , and it decodes from raw String into flow based repr (yet not mapped to case classes or user data types)

Decoder is what allows mapping data to typed representation (raw data repr may be useful for deriving decoders ,ie header from dataau be used to make a decoder that has mapping of names from file to names from case class)

Decoder after deriveratiom can be altered with combunators, eg. How to treat data that exceeded declared case class length? How to handle comments in input data (contramap) or map. High level API is what user could just implement himself with ease by transforming repr obtained from decoding to format repr.

Higher level API can extend reprs or even format to provide some nice methods like decode using headers.
Or decode map headers from first row

Format is actually alias over parser format & Printer format, because some printer formats just are not supported.
Or are different, eg. Particular tools export gives header ,but import don't assume header.

Note , predefined formats assume full data ,so for example full export ,if u use format that exports header , but your data is streamed , that header appeared only on beginning, if your service restarted the header is already emitted and will not be reemotted by external queue (probably), so you must handle such case on your own

Note on comments, low level API just exposes flow[(comment | Array[String],flow[comment | Array[String|NullT])

Comments are free to appear anywhere in csv, before any line ,incl first line which may be header , before EOF - trailing comment.

Parsing backend parses comments eagerly ,ie. It don't follow line by line ,but if there is a comment it proceeds till find legitimate row or EOF, so it essentially buffers.

Shapes expose comments as separate rows, so user and high level apis may want to first accumulate (mapstateful) and preprocess data to form of Commented[Array] (with drop of EOF comment or special repr for them).
However this can be done on data level.
So type for data with comments for decoder is Comment | Array[...], this essentially may mean that data may need to be prepeocessed before deriving decoder for it, eg to drop.comments or create commented row.
Or we can expose flow[commented[arr],flow[commented[arr] | commented[EOF]],
Where commented EOF is special type that is representing trailing comment.
Ox won't provide high level API for comments for now as they need some low level preprocessing usually.

8. Csv Printing
   CSv formats for printing (printer formats) decide shape of data that they accept. Usually they are same as parser formats so flow[(header,flow[Array[String | Null]
   Or flow[(Nothing,flow[String])]
   Essentially correaponding to parser RAW formats which already encode variance and subtype each other.
   Some parsers accept multiple shapes ,it's handled by subtyping of reprs, but some of them just accepts Flow[arr(...)] , in such cases Printer repr is just alternative : flow[] | csvflow[] this allows accepting both (via union subtyping).
   Some printer formats require header (because technology requires header).
   Format shape that dont has header means that particular tech requires header.
   Format shape that don't have header means that particular tech don't accept header.
   They are not subtypes of each other.
   However there are formats that don't care ,they accept header or no header , this maps to subtyping. Such format repr is super type of both format that requires header and format that require data only.
   Subtyping leads to compatibility between formats:
   Format that was parsed to shape that has header can be consumed by format that accepts header or data.
   So
   Type D
   csvflow[header,flow[D]] <: csvflow[header |D,flow[D]]

Means Printer[-In]:
Def print(t:In)
Printer[csvflow[(header|D,flow[D]] can accept subclass and is naturally contravariant as a consumer.
Note:
This subtyping is achwived on opaque types so we need to build apropriate hierarchy, doesn't matter if we use either ,union types , flow subtyping. Opaque types encapsulate it anyway and we expose only apropriate callback style operations (def transform). And toFlow that forms a safe flow to run but loses some preciseness about first element. (It becomes Flow[header | data] or flow[header | data | comment] or flow[firstElem | data] ,and user can just drop(1) and flow that had header, is not having it].

To be decided:
How to represent that format don't decide over first row semantics:
If it's data ,we habe flow[data] or csvflow[(Nothing,Data)] or csvFlow[(None,Data)]
If it's header we have csvflow[Some(header),data]
Or csvflow[(header,data)]
Or csv flow[commentedHeader,data]
Or basically a csvflow that has first row as header (unless it's empty)

But what if we have first row that format didn't define what it is?
It can be treated as both: header or data, we can model it with union ,either , sealed trait hierarchy, some other means, but important thing is to preserve proper subtyping that allow printer that is capable of printing header and data ,to print just data and just header ,but not other way around, so peonter format that requires header, can be given an entity that is both at same time. Also Printer that requires data can be given entity that is both at same time.
But Printer that requires both, cannot be given only header or only data unless data and header is same repr. So it may be better to represent it as H & D, for covariant shape.
So shape[+FirstRow, +Data]
Printer[-shape]
Printer[csvflow[Header,Flow[D]] can be given csvflow[header&D,flow[d]]
But not other way around.
And in particular, when D is same as H it conforms.

8 typed csvFlow proposal
CSv flows can be abatractwd with first element type and data type:
CsvFlow[+H, +D]
With subtypes:
DataOnly[Nothing, D], which is just a simple Flow[D].
Headed[H, D], which signals that the first row will be treated as a header.
Undecided[H, D], which means the first row treatment is not yet decided.

But I think "undecided" is a property of the row alone, not the whole wrapping flow.

So this may be a tag or:
Type Undecided[H,D], means that this entry is undecided between H and D.
Or maybe Header[H] should mean decided and simple H undecided ?
Or RawHeader and RawRow?

Trair Header[H] (marks H as header)
Trair Data[D]
Trair Undecided[D,H] extends Header[H],Data[D]

Means bulld would take two Params [H,D]

Actually I think we may need header decoder.
Then we would have possibility to
Format can be used to
9. Own type for a record - RawRecord

We do not hand decoders a bare IArray. A record is ours, in `codec/RawRecord.scala`, so the
properties a dialect gives it are the type's own rather than conventions on an array we do not own:
non-empty (a parse never yields a record of no cells), cell type (`String`, or `String | NullT`
where the dialect defines a null string), and comments where a comment marker is defined.

Owning it is what lets traits be mixed in and what keeps `IArray`'s own API from being the record's
API. It also gives the comment axis somewhere to live: a comment is not a row of cells and the
backend writes it with a different call, so it is a sibling case rather than a cell value.
