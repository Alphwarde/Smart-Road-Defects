"""Makes someone who has signed up a reviewer or an admin. Needed once, for the first admin.

Usage: python set_role.py someone@example.com admin
"""
import sys

from accounts import ROLES, Accounts
from database import Database
from errors import ApiError
from server2 import DATA_DIR

if __name__ == '__main__':
    if len(sys.argv) != 3:
        sys.exit(f'Usage: python set_role.py EMAIL {"|".join(ROLES)}')
    try:
        Accounts(Database(DATA_DIR), None).set_role(sys.argv[1], sys.argv[2])
    except ApiError as error:
        sys.exit(error.message)
    print(f'{sys.argv[1]} is now: {sys.argv[2]}')
