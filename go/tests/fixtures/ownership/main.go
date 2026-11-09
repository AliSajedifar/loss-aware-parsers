package ownership

type Outer struct { Inner struct { Value int } }
func Read(o Outer) int { return o.Inner.Value }
