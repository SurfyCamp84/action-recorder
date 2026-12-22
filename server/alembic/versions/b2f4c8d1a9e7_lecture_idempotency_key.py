"""lecture idempotency key

Revision ID: b2f4c8d1a9e7
Revises: 81ccad53f296
Create Date: 2026-12-22 15:30:00.000000

"""
from typing import Sequence, Union

from alembic import op
import sqlalchemy as sa


# revision identifiers, used by Alembic.
revision: str = 'b2f4c8d1a9e7'
down_revision: Union[str, Sequence[str], None] = '81ccad53f296'
branch_labels: Union[str, Sequence[str], None] = None
depends_on: Union[str, Sequence[str], None] = None


def upgrade() -> None:
    op.add_column('lectures', sa.Column('idempotency_key', sa.String(length=120), nullable=True))
    op.create_index('ix_lectures_idempotency_key', 'lectures', ['idempotency_key'], unique=True)


def downgrade() -> None:
    op.drop_index('ix_lectures_idempotency_key', table_name='lectures')
    op.drop_column('lectures', 'idempotency_key')
