package explicit
type Box[T any] struct { Value T }
func (b Box[T]) Read() T { return b.Value }
type Reader[T any] interface { Read() T }
func Make[T any](v T) Box[T] { return Box[T]{v} }
var Value = Make(1)
var Contract Reader[int] = Value
var Explicit Box[int]
