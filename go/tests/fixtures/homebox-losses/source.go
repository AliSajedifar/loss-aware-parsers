package witness

type Key interface{ ~int | ~string }
type Box[T Key] struct{ Value T }
func (_m *Box[T]) Get() T { return _m.Value }
func (b Box[T]) Read() T { return b.Value }
type Reader[T Key] interface{ Read() T }
type IntBox = Box[int]
type Callback[T any] func(T) T
type Embedded struct{ Box[int] }
type EmbeddedPointer struct{ *Box[int] }
func Pair[A, B any](a A, b B) B { return b }
func new(v int) *Box[int] { return &Box[int]{Value: v} }
func Use() {
    b := new(1)
    _ = b.Get()
    _ = Pair[int, string](1, "x")
    _ = Pair("x", 1)
    var r Reader[int] = *b
    _ = r.Read()
    _ = []byte("x")
    _ = (func(int) int)(func(v int) int { return v })
}

func Switch(value any) {
    switch v := value.(type) {
    case int: _ = v
    case string: _ = v
    default: _ = v
    }
    _ = (*Box[int])(nil)
    e := Embedded{Box: Box[int]{Value: 1}}
    _ = e.Box.Value
    _ = e.Get()
}
