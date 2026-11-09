// Package controls supplies source-derived role and alias controls.
package controls

type Plain struct {
 // F is a field.
 F int // field tail
}
// Read documents a method.
func (p Plain) Read() int { return p.F }
type Reader[T any] interface { Read() T }
type Box[T any] struct { Value T }
func (b Box[T]) Read() T { return b.Value }
type Alias[T any] = Box[T]
var A Alias[int]
var R Reader[int] = A
func Pair[T any](v T) (Box[T], Box[T]) { return Box[T]{v}, Box[T]{v} }
var One, Two = Pair(1)
func Roles(p Plain, nested Box[[]int]) (Plain, int) { return p, 1 }
type Embedded struct { Plain }
// Deliberately standalone.

var X, Y Plain
