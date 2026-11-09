"""Inert TEST-role source; the Parser never runs this function."""

from pricing import subtotal


def test_subtotal():
    assert subtotal(5, 3) == 15
