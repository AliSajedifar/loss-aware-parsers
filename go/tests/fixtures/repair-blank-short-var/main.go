package p

func pair() (int, int) { return 1, 2 }

func F() {
	_, b := pair()
	_ = b
}

func Range() { for _, b := range []int{1} { _ = b }; for _ = range []int{1} {} }
