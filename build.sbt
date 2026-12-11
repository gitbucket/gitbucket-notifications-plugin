name := "gitbucket-notifications-plugin"
organization := "io.github.gitbucket"
version := "1.12.0"
scalaVersion := "2.13.18"
gitbucketVersion := "4.49.0"
scalacOptions := Seq("-deprecation", "-language:postfixOps", "-feature")

libraryDependencies += "org.scalatest" %% "scalatest-funsuite" % "3.2.20" % Test

// Tests use their own GitBucket home (repositories, data, H2 database) under target/
Test / fork := true
Test / javaOptions += s"-Dgitbucket.home=${(target.value / "test-gitbucket-home").getAbsolutePath}"
