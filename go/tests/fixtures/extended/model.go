package extended

import "example.invalid/extended/helper"

type Runner interface { Run() }
type Worker struct { ID int `json:"id"` }
func (w *Worker) Run() { w.ID++ }
type Wrapped struct { *Worker }
type Box[T any] struct { Value T }
var Total int
func Exercise(w *Worker, wrap Wrapped, r Runner, e error) {
	w.Run()
	wrap.Run()
	r.Run()
	_ = e.Error()
	Total = w.ID
	helper.Ping()
	f := func() { Total++ }
	f()
	_ = Box[int]{Value: 1}
}
