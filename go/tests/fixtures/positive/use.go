package tiny

func Use(r Runner) {
	Local()
	r.Run()
}
