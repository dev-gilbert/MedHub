package rw.medhub.platform.tenant;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.CannotCreateTransactionException;

/**
 * Applies the authenticated request tenant to each new database transaction.
 * PostgreSQL SET LOCAL semantics ensure the setting is cleared at transaction end.
 */
public class TenantAwareTransactionManager extends DataSourceTransactionManager {

    public TenantAwareTransactionManager(DataSource dataSource) {
        super(dataSource);
    }

    @Override
    protected void doBegin(Object transaction, TransactionDefinition definition) {
        super.doBegin(transaction, definition);

        UUID tenantId = TenantContext.getTenantId();
        if (tenantId == null) {
            return;
        }

        Connection connection = DataSourceUtils.getConnection(obtainDataSource());
        try (PreparedStatement statement =
                     connection.prepareStatement("select set_config('app.tenant_id', ?, true)")) {
            statement.setString(1, tenantId.toString());
            statement.execute();
        } catch (SQLException exception) {
            throw new CannotCreateTransactionException(
                    "Could not establish PostgreSQL tenant context", exception);
        }
    }
}
