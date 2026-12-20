class ApiError(Exception):
    """A request the client got wrong. The message is shown to the user."""

    def __init__(self, status, message):
        super().__init__(message)
        self.status = status
        self.message = message
