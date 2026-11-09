package p

type Unit int

var Registry map[Unit]Unit

func F() { var local Unit; _ = local }
