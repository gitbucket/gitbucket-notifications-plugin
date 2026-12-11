import gitbucket.core.GitBucketCoreModule
import gitbucket.core.plugin.{AccountHookV2, PluginRegistry}
import gitbucket.core.service.AccountService
import gitbucket.core.util.{DatabaseConfig, FileUtil}
import gitbucket.notifications.model.{IssueNotification, NotificationsAccount, Watch}
import gitbucket.notifications.model.Profile._
import gitbucket.notifications.model.Profile.profile.blockingApi._
import io.github.gitbucket.solidbase.Solidbase
import io.github.gitbucket.solidbase.model.{Module, Version}
import liquibase.database.core.H2Database
import liquibase.database.jvm.JdbcConnection
import org.apache.commons.io.FileUtils
import org.scalatest.funsuite.AnyFunSuite

import java.io.File
import java.sql.DriverManager
import scala.util.{Random, Using}

class AccountRenameSpec extends AnyFunSuite {

  private val plugin = new Plugin()

  // Like GitBucket does when it loads the plugin
  plugin.accountHooks.foreach(PluginRegistry().addAccountHook)

  /** A new H2 database with GitBucket's tables and the plugin's tables up to (and including) `upTo`. */
  private def withTestDB[A](upTo: String = plugin.versions.last.getVersion)(action: Session => A): A =
    FileUtil.withTmpDir(new File(FileUtils.getTempDirectory, Random.alphanumeric.take(10).mkString)) { dir =>
      val (url, user, pass) = (DatabaseConfig.url(Some(dir.toString)), DatabaseConfig.user, DatabaseConfig.password)
      org.h2.Driver.load()
      Using.resource(DriverManager.getConnection(url, user, pass)) { conn =>
        val db = new H2Database()
        db.setConnection(new JdbcConnection(conn))
        val classLoader = Thread.currentThread.getContextClassLoader
        new Solidbase().migrate(conn, classLoader, db, GitBucketCoreModule)
        val versions = plugin.versions.takeWhile(_.getVersion != upTo) :+ plugin.versions.find(_.getVersion == upTo).get
        new Solidbase().migrate(conn, classLoader, db, new Module(plugin.pluginId, versions: _*))
      }
      Database.forURL(url, user, pass).withSession(action)
    }

  private def createAccount(userName: String)(implicit s: Session): Unit =
    AccountService.createAccount(userName, userName, userName, s"$userName@example.com", false, None, None)

  private def updateRule(constraintName: String)(implicit s: Session): String =
    Using.resource(
      s.conn.prepareStatement("SELECT UPDATE_RULE FROM INFORMATION_SCHEMA.REFERENTIAL_CONSTRAINTS WHERE CONSTRAINT_NAME = ?")
    ) { st =>
      st.setString(1, constraintName)
      Using.resource(st.executeQuery()) { rs => rs.next(); rs.getString(1) }
    }

  test("all account hooks of the plugin support renaming accounts") {
    assert(plugin.accountHooks.nonEmpty)
    assert(plugin.accountHooks.forall(_.isInstanceOf[AccountHookV2]))
  }

  test("the 1.12.0 migration lets NOTIFICATIONS_ACCOUNT follow account renames") {
    withTestDB("1.11.0") { implicit session =>
      assert(updateRule("IDX_NOTIFICATIONS_ACCOUNT_FK0") != "CASCADE")
    }
    withTestDB() { implicit session =>
      assert(updateRule("IDX_NOTIFICATIONS_ACCOUNT_FK0") == "CASCADE")
    }
  }

  test("without the 1.12.0 migration, renaming an account with notification settings fails") {
    withTestDB("1.11.0") { implicit session =>
      createAccount("alice")
      NotificationsAccounts.insert(NotificationsAccount("alice", disableEmail = true))

      intercept[java.sql.SQLException] {
        AccountService.renameAccount("alice", "alice2")
      }
    }
  }

  test("renaming an account keeps its notification settings, watches and issue subscriptions") {
    withTestDB() { implicit session =>
      createAccount("alice")
      createAccount("bob")

      NotificationsAccounts.insert(NotificationsAccount("alice", disableEmail = true))
      Watches.insertAll(
        Watch("alice", "alice-repo", "bob", Watch.Watching), // bob watches alice's repository
        Watch("bob", "bob-repo", "alice", Watch.Ignoring), // alice ignores bob's repository
        Watch("alice", "alice-repo", "alice", Watch.NotWatching)
      )
      IssueNotifications.insertAll(
        IssueNotification("alice", "alice-repo", 1, "bob", subscribed = true),
        IssueNotification("bob", "bob-repo", 2, "alice", subscribed = false)
      )

      AccountService.renameAccount("alice", "alice2")

      assert(NotificationsAccounts.list == List(NotificationsAccount("alice2", disableEmail = true)))
      assert(
        Watches.list.toSet == Set(
          Watch("alice2", "alice-repo", "bob", Watch.Watching),
          Watch("bob", "bob-repo", "alice2", Watch.Ignoring),
          Watch("alice2", "alice-repo", "alice2", Watch.NotWatching)
        )
      )
      assert(
        IssueNotifications.list.toSet == Set(
          IssueNotification("alice2", "alice-repo", 1, "bob", subscribed = true),
          IssueNotification("bob", "bob-repo", 2, "alice2", subscribed = false)
        )
      )
    }
  }

  test("renaming an account leaves other accounts' rows alone") {
    withTestDB() { implicit session =>
      createAccount("alice")
      createAccount("alicex")
      Watches.insert(Watch("alicex", "repo", "alicex", Watch.Watching))

      AccountService.renameAccount("alice", "alice2")

      assert(Watches.list == List(Watch("alicex", "repo", "alicex", Watch.Watching)))
    }
  }
}
