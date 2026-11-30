// Build, test and deploy on every change to main.
// Jenkins runs next to the app on the same server (see deploy/compose.yaml).
pipeline {
    agent any

    environment {
        JAVA_HOME = '/opt/jdk-25'
        PATH = "/opt/jdk-25/bin:${env.PATH}"
    }

    triggers {
        // Check GitHub for new commits every 5 minutes (works without opening the server to webhooks)
        pollSCM('H/5 * * * *')
    }

    options {
        disableConcurrentBuilds()
        timeout(time: 45, unit: 'MINUTES')
        buildDiscarder(logRotator(numToKeepStr: '20'))
    }

    stages {
        stage('Test') {
            steps {
                sh './mvnw -B verify'
            }
            post {
                always {
                    junit allowEmptyResults: true, testResults: 'target/surefire-reports/*.xml'
                }
            }
        }

        stage('Deploy') {
            steps {
                // Rebuilds the app image and replaces only the app container; the database keeps running
                sh '''
                    docker compose -p commuter -f deploy/compose.yaml \
                        --env-file /var/jenkins_home/commuter.env \
                        up -d --build --no-deps app
                '''
            }
        }

        stage('Check') {
            steps {
                // Wait for the new version to answer its health check
                sh '''
                    for i in $(seq 1 60); do
                        if docker compose -p commuter -f deploy/compose.yaml --env-file /var/jenkins_home/commuter.env \
                            exec -T app bash -c 'exec 3<>/dev/tcp/127.0.0.1/8080 && printf "GET /actuator/health HTTP/1.0\\r\\n\\r\\n" >&3 && grep -q UP <&3'; then
                            echo "App is up"; exit 0
                        fi
                        sleep 5
                    done
                    echo "App did not become healthy"; exit 1
                '''
            }
        }
    }
}
