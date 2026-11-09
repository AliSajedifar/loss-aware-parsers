package p
type T int
func G(v int) int { return v }
func H() { _ = T(1); _ = G(1) }
func Dynamic(f func(int) int) { _ = f(1) }
