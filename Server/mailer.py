"""Sends sign-in codes by email, using the SMTP_* environment variables."""
import logging
import os
import smtplib
import ssl
from email.message import EmailMessage


def send_code(email, code):
    host = os.environ.get('SMTP_HOST')
    if not host:
        logging.warning('SMTP_HOST is not set, so no email was sent. Code for %s: %s', email, code)
        return

    user = os.environ.get('SMTP_USER', '')
    message = EmailMessage()
    message['Subject'] = f'{code} is your Smart Road code'
    message['From'] = os.environ.get('MAIL_FROM') or user
    message['To'] = email
    message.set_content(
        f'Your Smart Road code is {code}. It works for 10 minutes.\n\n'
        "If you didn't ask for it, ignore this email and don't share the code."
    )
    with smtplib.SMTP(host, int(os.environ.get('SMTP_PORT', 587)), timeout=15) as smtp:
        smtp.starttls(context=ssl.create_default_context())
        if user:
            smtp.login(user, os.environ.get('SMTP_PASSWORD', ''))
        smtp.send_message(message)
