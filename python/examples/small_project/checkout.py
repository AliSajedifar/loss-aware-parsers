"""The callback is deliberately unknown to static analysis."""

from pricing import subtotal


def checkout(unit_price, quantity, notify):
    amount = subtotal(unit_price, quantity)
    notify(amount)
    return amount
