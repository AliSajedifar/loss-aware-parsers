package access
var G int
type S struct { F int }
func Probe(s *S) {
    G = 1
    (G) = 2
    G++
    (G)++
    _ = &G
    _ = &(G)
    s.F = 3
    (s.F) = 4
    s.F++
    (s.F)++
    _ = &s.F
    _ = &(s.F)
    for G = range []int{1} {}
}

var Ptr *int
func Controls(s *S) {
 _ = G
 _ = (s.F)
 (*Ptr) = 1
 for (s.F) = range []int{1} {}
 for _, (s.F) = range []int{1} {}
 (G) += 1
}
