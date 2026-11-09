package conversion
type Int int
func Named(x int) Int { return Int(x) }
func Generic[T ~int](x int) T { return T(x) }
