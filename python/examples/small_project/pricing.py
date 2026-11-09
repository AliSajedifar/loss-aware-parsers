"""Small arithmetic helpers for a static-analysis example."""


def subtotal(unit_price, quantity):
    return unit_price * quantity


class Receipt:
    def total(self, unit_price, quantity):
        return subtotal(unit_price, quantity)
